package com.auratrade.news;

import com.auratrade.news.MarketIntelligenceIngestionService.EventInput;
import com.auratrade.news.MarketIntelligenceIngestionService.EventType;
import com.auratrade.news.MarketIntelligenceIngestionService.Materiality;
import com.auratrade.news.MarketIntelligenceIngestionService.SourceDocument;
import com.auratrade.news.MarketIntelligenceSourceAdapter.DeliveryV1;
import java.io.IOException;
import java.io.StringReader;
import java.net.URI;
import java.time.Instant;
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
        EventType.MACRO_OR_POLICY);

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
  }

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final DateTimeFormatter OFFSET_DATE =
      DateTimeFormatter.ofPattern("d MMM uuuu HH:mm:ss xx", Locale.ENGLISH)
          .withResolverStyle(ResolverStyle.STRICT);
  private static final int MAX_XML_LENGTH = 1_000_000;
  private static final int MAX_ITEMS = 500;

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
    if (xml == null || xml.isBlank() || xml.length() > MAX_XML_LENGTH) {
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
      if (items.getLength() > MAX_ITEMS) {
        throw new IllegalArgumentException("Too many items in official RSS snapshot");
      }
      var deliveries = new ArrayList<DeliveryV1>(items.getLength());
      for (int i = 0; i < items.getLength(); i++) {
        var item = (Element) items.item(i);
        String title = childText(item, "title");
        String link = officialLink(childText(item, "link"), publisher.domain);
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
        var source =
            new SourceDocument(
                publisher.name,
                guid.isBlank() ? link : guid,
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
                publisher.eventType, Materiality.UNKNOWN, publisher.name, "{}", publishedAt);
        deliveries.add(new DeliveryV1(source, event));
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

  private static String officialLink(String text, String domain) {
    URI link = URI.create(text);
    String host = link.getHost();
    if ((!"https".equalsIgnoreCase(link.getScheme()) && !"http".equalsIgnoreCase(link.getScheme()))
        || host == null
        || !(domain.equalsIgnoreCase(host) || ("www." + domain).equalsIgnoreCase(host))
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
}
