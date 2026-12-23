package com.auratrade.news;

import com.auratrade.news.MarketIntelligenceIngestionService.EventInput;
import com.auratrade.news.MarketIntelligenceIngestionService.EventType;
import com.auratrade.news.MarketIntelligenceIngestionService.Materiality;
import com.auratrade.news.MarketIntelligenceIngestionService.SourceDocument;
import com.auratrade.news.MarketIntelligenceSourceAdapter.DeliveryV1;
import com.auratrade.platform.time.MarketZones;
import java.io.IOException;
import java.io.StringReader;
import java.net.URI;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.w3c.dom.Element;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import tools.jackson.databind.json.JsonMapper;

/** Converts an official RSS payload into evidence deliveries without making network requests. */
public final class OfficialRssAdapter {

  public enum Publisher {
    RBI(
        "Reserve Bank of India",
        "rbi.org.in",
        "https://rbi.org.in/scripts/Disclaimer.aspx",
        EventType.MACRO_OR_POLICY),
    SEBI(
        "Securities and Exchange Board of India",
        "sebi.gov.in",
        "https://www.sebi.gov.in/rss.html",
        EventType.REGULATORY_ACTION),
    PIB(
        "Press Information Bureau",
        "pib.gov.in",
        "https://www.pib.gov.in/content/693_2_Privacy.aspx?lang=1&reg=3",
        EventType.MACRO_OR_POLICY),
    NSE_ANNOUNCEMENTS(
        "NSE Corporate Announcements",
        "nseindia.com",
        "https://www.nseindia.in/static/rss-feed",
        EventType.CORPORATE_ANNOUNCEMENT),
    NSE_RESULTS(
        "NSE Financial Results",
        "nseindia.com",
        "https://www.nseindia.in/static/rss-feed",
        EventType.FINANCIAL_RESULTS),
    NSE_ACTIONS(
        "NSE Corporate Actions",
        "nseindia.com",
        "https://www.nseindia.in/static/rss-feed",
        EventType.CORPORATE_ANNOUNCEMENT),
    BSE_ANNOUNCEMENTS(
        "BSE Corporate Announcements",
        "bseindia.com",
        "https://www.bseindia.com/corporates/ann.html",
        EventType.CORPORATE_ANNOUNCEMENT);

    private final String name;
    private final String domain;
    private final String terms;
    private final EventType eventType;

    Publisher(String name, String domain, String terms, EventType eventType) {
      this.name = name;
      this.domain = domain;
      this.terms = terms;
      this.eventType = eventType;
    }

    boolean exchange() {
      return this == NSE_ANNOUNCEMENTS
          || this == NSE_RESULTS
          || this == NSE_ACTIONS
          || this == BSE_ANNOUNCEMENTS;
    }

    String sourceName() {
      return name;
    }

    String sourceReference() {
      return terms;
    }
  }

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final DateTimeFormatter OFFSET_DATE =
      DateTimeFormatter.ofPattern("d MMM uuuu HH:mm:ss xx", Locale.ENGLISH)
          .withResolverStyle(ResolverStyle.STRICT);
  private static final List<DateTimeFormatter> INDIAN_LOCAL_TIMES =
      List.of(
              "EEE, d MMM uuuu HH:mm:ss",
              "d MMM uuuu HH:mm:ss",
              "d-MMM-uuuu HH:mm:ss",
              "uuuu-MM-dd'T'HH:mm:ss")
          .stream()
          .map(pattern ->
              DateTimeFormatter.ofPattern(pattern, Locale.ENGLISH)
                  .withResolverStyle(ResolverStyle.STRICT))
          .toList();
  private static final Pattern BSE_CODE = Pattern.compile("[\\s,]*\\(\\d{5,7}\\)\\s*$");
  private static final int MAX_XML_LENGTH = 1_000_000;
  private static final int MAX_ITEMS = 500;

  /** One day of NSE announcements: 1,339 items by 18:05 on 2026-12-23. */
  private static final int MAX_NSE_ANNOUNCEMENTS = 5_000;

  private static final int MAX_BSE_XML_LENGTH = 8_000_000;
  private static final int NEWEST_BSE_ANNOUNCEMENTS = 1_000;

  private OfficialRssAdapter() {}

  /**
   * Converts an RSS snapshot. {@code seenAt} is the receipt time and {@code availableAt} is a
   * separately verified source-availability time. Unknown availability remains null so the existing
   * ingestion service quarantines it.
   */
  public static List<DeliveryV1> parse(
      Publisher publisher, String xml, Instant seenAt, Instant availableAt) {
    Objects.requireNonNull(publisher, "publisher");
    Objects.requireNonNull(seenAt, "seenAt");
    boolean bse = publisher == Publisher.BSE_ANNOUNCEMENTS;
    if (xml == null
        || xml.isBlank()
        || xml.length() > (bse ? MAX_BSE_XML_LENGTH : MAX_XML_LENGTH)) {
      throw new IllegalArgumentException("Missing or oversized official RSS snapshot");
    }
    try {
      var factory = DocumentBuilderFactory.newInstance();
      factory.setNamespaceAware(true);
      factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
      factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
      factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
      String content = xml.charAt(0) == '\uFEFF' ? xml.substring(1) : xml;
      var document = factory.newDocumentBuilder().parse(new InputSource(new StringReader(content)));
      String root = document.getDocumentElement().getLocalName();
      if (!"rss".equals(root) && !"RDF".equals(root)) {
        throw new IllegalArgumentException("Expected an RSS document");
      }
      var items = document.getElementsByTagNameNS("*", "item");
      int maxItems = publisher == Publisher.NSE_ANNOUNCEMENTS ? MAX_NSE_ANNOUNCEMENTS : MAX_ITEMS;
      if (!bse && items.getLength() > maxItems) {
        throw new IllegalArgumentException("Too many items in official RSS snapshot");
      }
      // BSE puts the newest first; what falls off here was read by an earlier poll of the day.
      int count = bse ? Math.min(items.getLength(), NEWEST_BSE_ANNOUNCEMENTS) : items.getLength();
      var deliveries = new ArrayList<DeliveryV1>(count);
      for (int i = 0; i < count; i++) {
        var item = (Element) items.item(i);
        String title = childText(item, "title");
        String link;
        try {
          link = officialLink(childText(item, "link"), publisher);
        } catch (IllegalArgumentException unusable) {
          if (publisher != Publisher.NSE_ANNOUNCEMENTS) {
            throw unusable;
          }
          continue; // NSE mixes in fund values without a link and a few broken ones: skip only
          // those
        }
        if (title.isBlank()) {
          throw new IllegalArgumentException("Official RSS item has no title");
        }
        String guid = childText(item, "guid");
        String date = childText(item, "pubDate");
        if (date.isBlank()) {
          date = childText(item, "date");
        }
        var raw = new LinkedHashMap<String, String>();
        raw.put("title", title);
        raw.put("link", link);
        raw.put("guid", guid);
        raw.put("publicationDate", date);
        raw.put("description", childText(item, "description"));
        Instant publishedAt = publicationTime(date);
        if (publishedAt == null) {
          publishedAt = indianPublicationTime(date);
          if (publishedAt != null) {
            raw.put("publicationTimezoneAssumed", MarketZones.IST.getId());
          }
        }
        var source =
            new SourceDocument(
                publisher.name,
                externalId(publisher, guid, link, title, date),
                link,
                title,
                publishedAt,
                seenAt,
                availableAt,
                "Official RSS; publisher terms apply",
                publisher.terms,
                JSON.writeValueAsString(raw),
                title);
        var event =
            new EventInput(
                publisher.eventType,
                Materiality.UNKNOWN,
                subject(publisher, title),
                "{}",
                publishedAt);
        deliveries.add(new DeliveryV1(source, event));
      }
      if (deliveries.isEmpty() && count > 0) {
        throw new IllegalArgumentException("No item in the RSS snapshot has an official link");
      }
      return List.copyOf(deliveries);
    } catch (ParserConfigurationException | SAXException | IOException ex) {
      throw new IllegalArgumentException("Unable to parse official RSS snapshot", ex);
    }
  }

  private static String childText(Element item, String name) {
    for (var child = item.getFirstChild(); child != null; child = child.getNextSibling()) {
      if (child instanceof Element element && name.equals(element.getLocalName())) {
        return element.getTextContent().strip();
      }
    }
    return "";
  }

  private static String externalId(
      Publisher publisher, String guid, String link, String title, String date) {
    if (!guid.isBlank()) {
      return guid;
    }
    if (!publisher.exchange()) {
      return link;
    }
    return java.util
        .UUID
        .nameUUIDFromBytes(
            (link + "\n" + title + "\n" + date).getBytes(java.nio.charset.StandardCharsets.UTF_8))
        .toString();
  }

  /** The company an exchange item is about: its title, without BSE's scrip code "(532722)". */
  private static String subject(Publisher publisher, String title) {
    String company =
        switch (publisher) {
          case NSE_ANNOUNCEMENTS, NSE_RESULTS -> title;
          case NSE_ACTIONS -> title.split(" - Ex-Date:", 2)[0];
          case BSE_ANNOUNCEMENTS -> BSE_CODE.matcher(title).replaceFirst("");
          default -> publisher.name;
        };
    return company.isBlank() ? publisher.name : company.strip();
  }

  private static String officialLink(String text, Publisher publisher) {
    URI link = URI.create(text);
    String host = link.getHost();
    String domain = publisher.domain;
    boolean nseArchive =
        "nseindia.com".equals(domain)
            && ("nsearchives.nseindia.com".equalsIgnoreCase(host)
                || "nsearchives.nseindia.in".equalsIgnoreCase(host)
                || "archives.nseindia.com".equalsIgnoreCase(host)
                || "www.nseindia.in".equalsIgnoreCase(host));
    if ((!"https".equalsIgnoreCase(link.getScheme()) && !"http".equalsIgnoreCase(link.getScheme()))
        || host == null
        || !(nseArchive
            || domain.equalsIgnoreCase(host)
            || ("www." + domain).equalsIgnoreCase(host))
        || link.getUserInfo() != null) {
      throw new IllegalArgumentException("RSS item link is outside the official publisher domain");
    }
    return link.toASCIIString();
  }

  private static Instant publicationTime(String date) {
    if (date.isBlank()) {
      return null;
    }
    try {
      return Instant.parse(date);
    } catch (DateTimeParseException ignored) {
      try {
        return ZonedDateTime.parse(date, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
      } catch (DateTimeParseException notRfc1123) {
        try {
          return OffsetDateTime.parse(date, OFFSET_DATE).toInstant();
        } catch (DateTimeParseException unknown) {
          return null;
        }
      }
    }
  }

  private static Instant indianPublicationTime(String date) {
    for (DateTimeFormatter format : INDIAN_LOCAL_TIMES) {
      try {
        return LocalDateTime.parse(date, format).atZone(MarketZones.IST).toInstant();
      } catch (DateTimeParseException unmatched) {
        // Try the next known Indian exchange or official feed format.
      }
    }
    return null;
  }
}
