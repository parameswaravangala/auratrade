package com.auratrade.intelligence;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;

/** Shared research orchestration; live and replay adapters supply the market window. */
@Service
final class IntradayResearchPipeline {
  private final IntradayRunRecorder recorder;
  private final IntradayRecommendationPublisher publisher;

  IntradayResearchPipeline(
      IntradayRunRecorder recorder, IntradayRecommendationPublisher publisher) {
    this.recorder = recorder;
    this.publisher = publisher;
  }

  record Result(long runId, String strategy, String status, int published) {}

  List<Result> evaluateLive(Instant start, String source) {
    return publishCompleted(recorder.record(start, source));
  }

  List<Result> evaluateWindow(IntradayWindowReader.Window window) {
    return publishCompleted(recorder.recordWindow(window));
  }

  private List<Result> publishCompleted(List<IntradayRunRecorder.Recorded> runs) {
    List<Result> result = new ArrayList<>();
    for (var run : runs) {
      int published =
          "COMPLETED".equals(run.status()) ? publisher.publish(run.runId()).size() : 0;
      result.add(new Result(run.runId(), run.strategy(), run.status(), published));
    }
    return List.copyOf(result);
  }
}
