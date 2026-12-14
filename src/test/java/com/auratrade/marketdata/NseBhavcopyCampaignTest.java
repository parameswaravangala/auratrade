package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class NseBhavcopyCampaignTest {

  @Test
  void fileNamesMatchTheNseArchiveNamesOfTheFounderFiles() {
    assertThat(NseBhavcopyCampaign.fileName(LocalDate.of(2014, 3, 22)))
        .isEqualTo("cm22MAR2014bhav.csv.zip");
    assertThat(NseBhavcopyCampaign.fileName(LocalDate.of(2015, 2, 28)))
        .isEqualTo("cm28FEB2015bhav.csv.zip");
    assertThat(NseBhavcopyCampaign.fileName(LocalDate.of(2016, 10, 30)))
        .isEqualTo("cm30OCT2016bhav.csv.zip");
    assertThat(NseBhavcopyCampaign.fileName(LocalDate.of(2017, 10, 19)))
        .isEqualTo("cm19OCT2017bhav.csv.zip");
  }
}
