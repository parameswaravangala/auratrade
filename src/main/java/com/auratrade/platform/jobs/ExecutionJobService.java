package com.auratrade.platform.jobs;

import jakarta.annotation.PostConstruct;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Shared execution framework for long-running user initiated work.
 *
 * <p>Job state and events are persisted before being broadcast. SSE clients can reconnect with
 * Last-Event-ID and replay missed events. Business modules report stages/progress through Reporter;
 * they do not own transport, persistence or lifecycle concerns.
 */
@Service
public class ExecutionJobService implements AutoCloseable {
  public enum Status {
    QUEUED,
    RUNNING,
    COMPLETED,
    FAILED,
    CANCELLED
  }

  public record StageDefinition(String id, String name, int sequence) {}

  public record Stage(
      String id,
      String name,
      int sequence,
      String status,
      int completed,
      int total,
      String message,
      Instant startedAt,
      Instant finishedAt) {}

  public record Snapshot(
      UUID id,
      String type,
      String displayName,
      Status status,
      List<Stage> stages,
      String currentStageId,
      int progressCompleted,
      int progressTotal,
      String message,
      JsonNode result,
      String error,
      Instant createdAt,
      Instant startedAt,
      Instant finishedAt) {}

  public record Event(long eventId, UUID jobId, String type, Instant timestamp, Snapshot job) {}

  @FunctionalInterface
  public interface Task {
    Object run(Reporter reporter) throws Exception;
  }

  public interface Reporter {
    void stage(String id, String name, int sequence, int total);

    void progress(int completed, int total, String message);

    void checkCancelled();
  }

  private static final class Channel {
    final List<SseEmitter> emitters = new ArrayList<>();
    ScheduledFuture<?> keepalive;
  }

  private final JdbcClient jdbc;
  private final ObjectMapper mapper;
  private final ScheduledExecutorService keepalives =
      Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "aura-execution-sse-heartbeat");
        t.setDaemon(true);
        return t;
      });
  private final ExecutorService workers =
      Executors.newFixedThreadPool(
          3,
          r -> {
            Thread t = new Thread(r, "aura-execution-job");
            t.setDaemon(true);
            return t;
          });
  private final Map<UUID, Channel> channels = new ConcurrentHashMap<>();
  private final Map<UUID, AtomicBoolean> cancellations = new ConcurrentHashMap<>();

  public ExecutionJobService(JdbcClient jdbc, ObjectMapper mapper) {
    this.jdbc = jdbc;
    this.mapper = mapper;
  }

  public Snapshot submit(String type, String displayName, Task task) {
    return submit(type, displayName, List.of(), task);
  }

  public Snapshot submit(String type, String displayName, List<StageDefinition> plan, Task task) {
    UUID id = UUID.randomUUID();
    Instant now = Instant.now();
    List<Stage> initialStages =
        plan.stream()
            .map(s -> new Stage(s.id(), s.name(), s.sequence(), "pending", 0, 0, null, null, null))
            .toList();
    jdbc.sql(
            """
            insert into execution_job(id, job_type, display_name, status, stages_json, created_at)
            values (:id, :type, :name, 'QUEUED', :stages, :created)
            """)
        .param("id", id)
        .param("type", type)
        .param("name", displayName)
        .param("stages", write(initialStages))
        .param("created", Timestamp.from(now))
        .update();
    cancellations.put(id, new AtomicBoolean());
    append(id, "JOB_QUEUED");
    workers.execute(() -> execute(id, task));
    return get(id);
  }

  /** A local worker queue cannot resume arbitrary Java lambdas after a process restart. */
  @PostConstruct
  void markInterruptedJobs() {
    List<UUID> interrupted =
        jdbc.sql("select id from execution_job where status in ('QUEUED', 'RUNNING')")
            .query(UUID.class)
            .list();
    for (UUID id : interrupted) {
      finishFailure(
          id, Status.FAILED, "Server restarted before this job completed; submit it again.");
    }
  }

  public Snapshot get(UUID id) {
    return jdbc.sql(
            """
            select id, job_type, display_name, status, stages_json, current_stage_id,
                   progress_completed, progress_total, message, result_json, error,
                   created_at, started_at, finished_at
            from execution_job where id = :id
            """)
        .param("id", id)
        .query((rs, n) -> {
          JsonNode result = readResult(rs.getString(10));
          return new Snapshot(
              rs.getObject(1, UUID.class),
              rs.getString(2),
              rs.getString(3),
              Status.valueOf(rs.getString(4)),
              readStages(rs.getString(5)),
              rs.getString(6),
              rs.getInt(7),
              rs.getInt(8),
              rs.getString(9),
              result,
              rs.getString(11),
              rs.getTimestamp(12).toInstant(),
              rs.getTimestamp(13) == null ? null : rs.getTimestamp(13).toInstant(),
              rs.getTimestamp(14) == null ? null : rs.getTimestamp(14).toInstant());
        })
        .optional()
        .orElseThrow(() -> new IllegalArgumentException("unknown job " + id));
  }

  /** The most recent jobs, newest first (jobs dashboard, ADR 0080). */
  public List<Snapshot> recent(int limit) {
    return jdbc
        .sql("select id from execution_job order by created_at desc, id limit :limit")
        .param("limit", limit)
        .query(UUID.class)
        .list()
        .stream()
        .map(this::get)
        .toList();
  }

  public boolean cancel(UUID id) {
    Snapshot job = get(id);
    if (job.status() == Status.COMPLETED
        || job.status() == Status.FAILED
        || job.status() == Status.CANCELLED) {
      return false;
    }
    AtomicBoolean token = cancellations.get(id);
    if (token == null) {
      return false;
    }
    token.set(true);
    updateMessage(id, "Cancellation requested");
    append(id, "JOB_CANCEL_REQUESTED");
    return true;
  }

  public SseEmitter subscribe(UUID id, long afterEventId) {
    get(id); // Fail fast for an unknown id.
    SseEmitter emitter = new SseEmitter(0L);
    Channel channel = channels.computeIfAbsent(id, ignored -> new Channel());
    synchronized (channel) {
      List<Event> missed =
          jdbc.sql(
                  """
                  select id, payload from execution_job_event
                  where job_id = :job and id > :after order by id
                  """)
              .param("job", id)
              .param("after", afterEventId)
              .query((rs, n) -> readEvent(rs.getString(2)))
              .list();
      try {
        for (Event event : missed) send(emitter, event);
        Snapshot snapshot = get(id);
        if (terminal(snapshot.status())) {
          emitter.complete();
          return emitter;
        }
        channel.emitters.add(emitter);
        if (channel.keepalive == null) {
          channel.keepalive =
              keepalives.scheduleAtFixedRate(() -> heartbeat(channel), 15, 15, TimeUnit.SECONDS);
        }
      } catch (Exception e) {
        emitter.completeWithError(e);
        return emitter;
      }
    }
    emitter.onCompletion(() -> remove(channel, emitter));
    emitter.onTimeout(() -> remove(channel, emitter));
    emitter.onError(error -> remove(channel, emitter));
    return emitter;
  }

  private void execute(UUID id, Task task) {
    try {
      jdbc.sql(
              "update execution_job set status='RUNNING', started_at=:at where id=:id and status='QUEUED'")
          .param("at", Timestamp.from(Instant.now()))
          .param("id", id)
          .update();
      append(id, "JOB_STARTED");
      Reporter reporter = new JobReporter(id);
      Object result = task.run(reporter);
      reporter.checkCancelled();
      completeRunningStage(id);
      jdbc.sql(
              """
              update execution_job set status='COMPLETED', result_json=:result, finished_at=:at,
                     message='Completed'
              where id=:id
              """)
          .param("result", mapper.writeValueAsString(result))
          .param("at", Timestamp.from(Instant.now()))
          .param("id", id)
          .update();
      cancellations.remove(id);
      append(id, "JOB_COMPLETED");
    } catch (Cancelled e) {
      finishFailure(id, Status.CANCELLED, "Cancelled");
    } catch (Exception e) {
      finishFailure(id, Status.FAILED, safeMessage(e));
    }
  }

  private void completeRunningStage(UUID id) {
    List<Stage> stages =
        get(id).stages().stream()
            .map(s ->
                "running".equals(s.status())
                    ? new Stage(
                        s.id(),
                        s.name(),
                        s.sequence(),
                        "completed",
                        s.total(),
                        s.total(),
                        s.message(),
                        s.startedAt(),
                        Instant.now())
                    : s)
            .toList();
    jdbc.sql("update execution_job set stages_json=:stages, current_stage_id=null where id=:id")
        .param("stages", write(stages))
        .param("id", id)
        .update();
  }

  private void finishFailure(UUID id, Status status, String error) {
    List<Stage> finalStages =
        get(id).stages().stream()
            .map(s ->
                "running".equals(s.status())
                    ? new Stage(
                        s.id(),
                        s.name(),
                        s.sequence(),
                        status == Status.FAILED ? "failed" : "skipped",
                        s.completed(),
                        s.total(),
                        error,
                        s.startedAt(),
                        Instant.now())
                    : "pending".equals(s.status())
                        ? new Stage(
                            s.id(),
                            s.name(),
                            s.sequence(),
                            "skipped",
                            0,
                            0,
                            error,
                            null,
                            Instant.now())
                        : s)
            .toList();
    jdbc.sql(
            """
            update execution_job set status=:status, error=:error, message=:message,
              stages_json=:stages, finished_at=:at where id=:id
            """)
        .param("status", status.name())
        .param("error", error)
        .param("message", error)
        .param("stages", write(finalStages))
        .param("at", Timestamp.from(Instant.now()))
        .param("id", id)
        .update();
    cancellations.remove(id);
    append(id, status == Status.CANCELLED ? "JOB_CANCELLED" : "JOB_FAILED");
  }

  private final class JobReporter implements Reporter {
    private final UUID id;

    JobReporter(UUID id) {
      this.id = id;
    }

    @Override
    public void stage(String stageId, String name, int sequence, int total) {
      synchronized (channels.computeIfAbsent(id, ignored -> new Channel())) {
        Snapshot current = get(id);
        List<Stage> stages = new ArrayList<>();
        Instant now = Instant.now();
        boolean found = false;
        for (Stage old : current.stages()) {
          if ("running".equals(old.status())) {
            stages.add(
                new Stage(
                    old.id(),
                    old.name(),
                    old.sequence(),
                    "completed",
                    old.total(),
                    old.total(),
                    old.message(),
                    old.startedAt(),
                    now));
          } else if (old.id().equals(stageId)) {
            stages.add(
                new Stage(
                    old.id(), old.name(), old.sequence(), "running", 0, total, null, now, null));
            found = true;
          } else {
            stages.add(old);
          }
        }
        if (!found) {
          stages.add(new Stage(stageId, name, sequence, "running", 0, total, null, now, null));
        }
        stages.sort(java.util.Comparator.comparingInt(Stage::sequence));
        jdbc.sql(
                """
                update execution_job set stages_json=:stages, current_stage_id=:stage,
                  progress_completed=0, progress_total=:total, message=:message where id=:id
                """)
            .param("stages", write(stages))
            .param("stage", stageId)
            .param("total", total)
            .param("message", name)
            .param("id", id)
            .update();
        append(id, "STAGE_STARTED");
      }
      checkCancelled();
    }

    @Override
    public void progress(int completed, int total, String message) {
      checkCancelled();
      Channel channel = channels.computeIfAbsent(id, ignored -> new Channel());
      synchronized (channel) {
        jdbc.sql(
                """
                update execution_job set progress_completed=:completed, progress_total=:total,
                  message=:message, stages_json=:stages where id=:id
                """)
            .param("completed", completed)
            .param("total", total)
            .param("message", message)
            .param("stages", write(updateCurrentStage(get(id).stages(), completed, total, message)))
            .param("id", id)
            .update();
        append(id, "PROGRESS");
      }
    }

    @Override
    public void checkCancelled() {
      AtomicBoolean token = cancellations.get(id);
      if (token != null && token.get()) throw new Cancelled();
    }
  }

  private List<Stage> updateCurrentStage(
      List<Stage> stages, int completed, int total, String message) {
    return stages.stream()
        .map(s ->
            "running".equals(s.status())
                ? new Stage(
                    s.id(),
                    s.name(),
                    s.sequence(),
                    "running",
                    completed,
                    total,
                    message,
                    s.startedAt(),
                    null)
                : s)
        .toList();
  }

  private void updateMessage(UUID id, String message) {
    jdbc.sql("update execution_job set message=:message where id=:id")
        .param("message", message)
        .param("id", id)
        .update();
  }

  private void append(UUID id, String type) {
    Channel channel = channels.computeIfAbsent(id, ignored -> new Channel());
    synchronized (channel) {
      Snapshot snapshot = get(id);
      String payload;
      try {
        payload = mapper.writeValueAsString(new Event(0, id, type, Instant.now(), snapshot));
      } catch (JacksonException e) {
        throw new IllegalStateException("cannot serialize job event", e);
      }
      long eventId =
          jdbc.sql(
                  """
                  insert into execution_job_event(job_id, event_type, payload, created_at)
                  values (:job, :type, :payload, :at) returning id
                  """)
              .param("job", id)
              .param("type", type)
              .param("payload", payload)
              .param("at", Timestamp.from(Instant.now()))
              .query(Long.class)
              .single();
      Event event = new Event(eventId, id, type, Instant.now(), snapshot);
      try {
        String finalPayload = mapper.writeValueAsString(event);
        jdbc.sql("update execution_job_event set payload=:payload where id=:id")
            .param("payload", finalPayload)
            .param("id", eventId)
            .update();
      } catch (JacksonException e) {
        throw new IllegalStateException(e);
      }
      for (SseEmitter emitter : List.copyOf(channel.emitters)) {
        try {
          send(emitter, event);
        } catch (Exception e) {
          channel.emitters.remove(emitter);
          emitter.completeWithError(e);
        }
      }
    }
  }

  private static void send(SseEmitter emitter, Event event) throws java.io.IOException {
    emitter.send(SseEmitter.event().id(Long.toString(event.eventId())).name("job").data(event));
  }

  private void remove(Channel channel, SseEmitter emitter) {
    synchronized (channel) {
      channel.emitters.remove(emitter);
      if (channel.emitters.isEmpty() && channel.keepalive != null) {
        channel.keepalive.cancel(false);
        channel.keepalive = null;
      }
    }
  }

  private void heartbeat(Channel channel) {
    synchronized (channel) {
      for (SseEmitter emitter : List.copyOf(channel.emitters)) {
        try {
          emitter.send(SseEmitter.event().comment("keepalive"));
        } catch (Exception e) {
          channel.emitters.remove(emitter);
          emitter.completeWithError(e);
        }
      }
      if (channel.emitters.isEmpty() && channel.keepalive != null) {
        channel.keepalive.cancel(false);
        channel.keepalive = null;
      }
    }
  }

  private List<Stage> readStages(String json) {
    try {
      return mapper.readValue(
          json, mapper.getTypeFactory().constructCollectionType(List.class, Stage.class));
    } catch (Exception e) {
      throw new IllegalStateException("invalid persisted job stages", e);
    }
  }

  private JsonNode readResult(String json) {
    try {
      return json == null ? null : mapper.readTree(json);
    } catch (Exception e) {
      throw new IllegalStateException("invalid persisted job result", e);
    }
  }

  private Event readEvent(String json) {
    try {
      return mapper.readValue(json, Event.class);
    } catch (Exception e) {
      throw new IllegalStateException("invalid persisted job event", e);
    }
  }

  private String write(Object value) {
    try {
      return mapper.writeValueAsString(value);
    } catch (JacksonException e) {
      throw new IllegalStateException(e);
    }
  }

  private static boolean terminal(Status status) {
    return status == Status.COMPLETED || status == Status.FAILED || status == Status.CANCELLED;
  }

  private static String safeMessage(Exception e) {
    String message = e.getMessage();
    return message == null
        ? e.getClass().getSimpleName()
        : e.getClass().getSimpleName() + ": " + message;
  }

  private static final class Cancelled extends RuntimeException {}

  @Override
  public void close() {
    workers.shutdownNow();
    keepalives.shutdownNow();
  }
}
