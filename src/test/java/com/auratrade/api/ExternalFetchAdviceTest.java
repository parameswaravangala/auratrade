package com.auratrade.api;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.auratrade.news.OfficialRssCollector;
import com.auratrade.platform.externalfetch.ExternalFetchGate.ExternalFetchDisabled;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ExternalFetchAdviceTest {

  @Test
  void aRefusedOutsideFetchAnswers503WithTheReason() throws Exception {
    var collector = mock(OfficialRssCollector.class);
    when(collector.collect(any())).thenThrow(new ExternalFetchDisabled("Official RSS collection"));
    MockMvc mvc =
        MockMvcBuilders.standaloneSetup(new ExchangeRssController(collector))
            .setControllerAdvice(new ExternalFetchAdvice())
            .build();

    mvc.perform(post("/api/v1/operations/intelligence/exchange-feeds/NSE_ACTIONS/collect"))
        .andExpect(status().isServiceUnavailable())
        .andExpect(jsonPath("$.detail").isString());
  }
}
