package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.PostgresIntegrationTest;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class NseListingRefreshIT extends PostgresIntegrationTest {

  @Autowired NseListingRefresh refresh;
  @Autowired JdbcClient jdbc;

  @Test
  @Transactional
  void aNewListReplacesTheOldOne() {
    var day = LocalDate.of(2026, 8, 17);
    refresh.replace(
        List.of(
            new NseListingFeed.Listing("A", "INE00000A014", day),
            new NseListingFeed.Listing("B", "INE00000A022", day)),
        Instant.parse("2026-12-24T02:00:00Z"));
    refresh.replace(
        List.of(new NseListingFeed.Listing("B", "INE00000A022", day.plusDays(1))),
        Instant.parse("2026-12-25T02:00:00Z"));

    assertThat(
            jdbc.sql("select symbol || ' ' || listed_on from nse_listing")
                .query(String.class)
                .list())
        .containsExactly("B 2026-08-18");
  }
}
