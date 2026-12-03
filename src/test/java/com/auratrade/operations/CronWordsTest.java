package com.auratrade.operations;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class CronWordsTest {

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "0 */15 * * * *       | every 15 minutes",
        "0 0 7 * * *          | daily at 07:00",
        "0 30 19 * * *        | daily at 19:30",
        "0 10 20 * * *        | daily at 20:10",
        "0 0,30 9 * * *       | daily at 09:00 and 09:30",
        "0 15,45 20-23 * * *  | daily at :15 and :45 past each hour from 20:00 to 23:00",
        "0 30 20-23 * * *     | daily at 20:30, 21:30, 22:30 and 23:30",
        "0 5 * * * *          | every hour at :05",
        "0 0 7 * * MON-FRI    | cron 0 0 7 * * MON-FRI",
        "30 0 7 * * *         | cron 30 0 7 * * *",
        "0 0 25 * * *         | cron 0 0 25 * * *",
        "nonsense             | cron nonsense",
      })
  void describesTheShapesOurJobsUse(String cron, String words) {
    assertThat(CronWords.describe(cron)).isEqualTo(words);
  }

  @ParameterizedTest
  @CsvSource({"''"})
  void blankMeansNoSchedule(String cron) {
    assertThat(CronWords.describe(cron)).isEqualTo("no schedule");
    assertThat(CronWords.describe(null)).isEqualTo("no schedule");
  }
}
