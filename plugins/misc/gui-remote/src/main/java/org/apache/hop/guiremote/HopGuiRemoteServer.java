/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements. See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0.
 */

package org.apache.hop.guiremote;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.hop.core.extension.ExtensionPointPluginType;
import org.apache.hop.core.logging.ILogChannel;
import org.apache.hop.core.Result;
import org.apache.hop.core.extension.ExtensionPointHandler;
import org.apache.hop.core.extension.HopExtensionPoint;
import org.apache.hop.core.logging.LogLevel;
import org.apache.hop.pipeline.PipelineExecutionConfiguration;
import org.apache.hop.workflow.WorkflowExecutionConfiguration;
import org.apache.hop.core.logging.HopLogStore;
import org.apache.hop.core.plugins.IPlugin;
import org.apache.hop.core.plugins.PluginRegistry;
import org.apache.hop.ui.hopgui.HopGui;
import org.apache.hop.ui.hopgui.file.IHopFileTypeHandler;
import org.apache.hop.ui.hopgui.file.empty.EmptyHopFileTypeHandler;
import org.apache.hop.ui.hopgui.file.pipeline.HopGuiPipelineGraph;
import org.apache.hop.ui.hopgui.file.workflow.HopGuiWorkflowGraph;
import org.apache.hop.pipeline.PipelineMeta;
import org.apache.hop.pipeline.engine.IEngineComponent;
import org.apache.hop.pipeline.engine.IPipelineEngine;
import org.apache.hop.workflow.WorkflowMeta;
import org.apache.hop.workflow.engine.IWorkflowEngine;
import org.apache.hop.ui.hopgui.perspective.TabItemHandler;
import org.apache.hop.ui.hopgui.perspective.explorer.ExplorerPerspective;
import org.eclipse.swt.widgets.Display;

/**
 * HTTP service listening on 127.0.0.1 only; requests must carry "Authorization: Bearer &lt;token&gt;".
 * The port and token are written to ~/.hop-gui-remote.json (mode 600), which the MCP server reads.
 *
 * <pre>
 * POST /status                     current project, active tab, all tabs and unsaved state
 * POST /open      {"file": "..."}  open a file (switch to it if already open)
 * POST /activate  {"file": "..."}  switch to an already open tab
 * POST /save      {"file"?}        save (defaults to the active tab)
 * POST /close     {"file"?, "force"?}  close (refused by default when there are unsaved changes)
 * POST /reload    {"file"?}        reload from disk
 * POST /run       {"file"?}        run in the GUI (same as clicking Run)
 * POST /stop      {"file"?}        stop
 * POST /preview   {"file"?}        preview (opens a GUI dialog, asynchronous)
 * POST /project   {"name": "..."}  switch project
 * </pre>
 */
public class HopGuiRemoteServer {

  private static final HopGuiRemoteServer INSTANCE = new HopGuiRemoteServer();
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final long UI_TIMEOUT_MS = 30_000;

  private HttpServer server;
  private String token;
  private ILogChannel log;

  public static HopGuiRemoteServer getInstance() {
    return INSTANCE;
  }

  public synchronized void start(ILogChannel log) throws IOException {
    if (server != null) {
      return;
    }
    this.log = log;
    int port = parsePort(System.getenv("HOP_GUI_REMOTE_PORT"), 0); // 0 = random port
    byte[] raw = new byte[24];
    new SecureRandom().nextBytes(raw);
    token = HexFormat.of().formatHex(raw);

    server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 0);
    server.setExecutor(
        Executors.newFixedThreadPool(
            2,
            r -> {
              Thread t = new Thread(r, "hop-gui-remote");
              t.setDaemon(true);
              return t;
            }));
    server.createContext("/", this::handle);
    server.start();
    writeInfoFile();
    log.logBasic("Hop GUI remote API listening on 127.0.0.1:" + server.getAddress().getPort());
  }

  // ---------------------------------------------------------------- http

  private void handle(HttpExchange ex) throws IOException {
    Map<String, Object> result;
    int code = 200;
    try {
      if (!authorized(ex)) {
        send(ex, 401, Map.of("ok", false, "error", "unauthorized"));
        return;
      }
      String path = ex.getRequestURI().getPath();
      Map<String, Object> body = readBody(ex);
      String file = str(body.get("file"));
      result =
          switch (path) {
            case "/status" -> onUi(this::status);
            case "/open" -> onUi(() -> open(required(file, "file")));
            case "/activate" -> onUi(() -> activate(required(file, "file")));
            case "/save" -> onUi(() -> save(file));
            case "/close" -> onUi(() -> close(file, Boolean.TRUE.equals(body.get("force"))));
            case "/reload" -> onUi(() -> act(file, "reload"));
            case "/run" -> onUi(() -> run(file, body));
            case "/stop" -> onUi(() -> act(file, "stop"));
            case "/preview" -> onUiAsync(() -> act(file, "preview"));
            case "/project" -> onUi(() -> project(required(str(body.get("name")), "name")));
            case "/run-status" ->
                onUi(
                    () ->
                        runStatus(file, body.get("log_lines") == null ? 200 : ((Number) body.get("log_lines")).intValue()));
            default -> throw new IllegalArgumentException("unknown endpoint: " + path);
          };
    } catch (IllegalArgumentException e) {
      code = 400;
      result = Map.of("ok", false, "error", String.valueOf(e.getMessage()));
    } catch (Exception e) {
      code = 500;
      Throwable c = e.getCause() != null ? e.getCause() : e;
      result = Map.of("ok", false, "error", String.valueOf(c));
      if (log != null) {
        log.logError("Hop GUI remote error", e);
      }
    }
    send(ex, code, result);
  }

  private boolean authorized(HttpExchange ex) {
    String h = ex.getRequestHeaders().getFirst("Authorization");
    String expected = "Bearer " + token;
    return h != null
        && MessageDigest.isEqual(
            h.getBytes(StandardCharsets.UTF_8), expected.getBytes(StandardCharsets.UTF_8));
  }

  @SuppressWarnings("unchecked")
  private Map<String, Object> readBody(HttpExchange ex) throws IOException {
    try (InputStream in = ex.getRequestBody()) {
      byte[] b = in.readAllBytes();
      if (b.length == 0) {
        return Map.of();
      }
      return MAPPER.readValue(b, Map.class);
    }
  }

  private void send(HttpExchange ex, int code, Object body) throws IOException {
    byte[] b = MAPPER.writeValueAsBytes(body);
    ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
    ex.sendResponseHeaders(code, b.length);
    try (OutputStream os = ex.getResponseBody()) {
      os.write(b);
    }
  }

  // ---------------------------------------------------------------- ui thread

  private Map<String, Object> onUi(Callable<Map<String, Object>> task) throws Exception {
    Display display = Display.getDefault();
    AtomicReference<Map<String, Object>> res = new AtomicReference<>();
    AtomicReference<Exception> err = new AtomicReference<>();
    Object lock = new Object();
    display.asyncExec(
        () -> {
          try {
            res.set(task.call());
          } catch (Exception e) {
            err.set(e);
          } finally {
            synchronized (lock) {
              lock.notifyAll();
            }
          }
        });
    long deadline = System.currentTimeMillis() + UI_TIMEOUT_MS;
    synchronized (lock) {
      while (res.get() == null && err.get() == null) {
        long left = deadline - System.currentTimeMillis();
        if (left <= 0) {
          throw new IllegalStateException("Hop GUI did not respond (a dialog may be open); handle it in Hop GUI and retry");
        }
        lock.wait(left);
      }
    }
    if (err.get() != null) {
      throw err.get();
    }
    return res.get();
  }

  /** Actions that open a modal dialog: queue them and return immediately so the request is not blocked. */
  private Map<String, Object> onUiAsync(Callable<Map<String, Object>> task) {
    Display.getDefault()
        .asyncExec(
            () -> {
              try {
                task.call();
              } catch (Exception e) {
                if (log != null) {
                  log.logError("Hop GUI remote async error", e);
                }
              }
            });
    return Map.of("ok", true, "queued", true);
  }

  // ---------------------------------------------------------------- actions

  private Map<String, Object> status() {
    HopGui gui = HopGui.getInstance();
    ExplorerPerspective ep = HopGui.getExplorerPerspective();
    IHopFileTypeHandler active = gui.getActiveFileTypeHandler();
    List<Map<String, Object>> tabs = new ArrayList<>();
    if (ep != null) {
      for (TabItemHandler t : ep.getItems()) {
        tabs.add(describe(t.getTypeHandler(), active));
      }
    }
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("ok", true);
    m.put("project", gui.getVariables().getVariable("HOP_PROJECT_NAME"));
    m.put("environment", gui.getVariables().getVariable("HOP_ENVIRONMENT_NAME"));
    m.put("projectHome", gui.getVariables().getVariable("PROJECT_HOME"));
    m.put("active", isEmpty(active) ? null : active.getFilename());
    m.put("tabs", tabs);
    return m;
  }

  private Map<String, Object> describe(IHopFileTypeHandler h, IHopFileTypeHandler active) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("name", h.getName());
    m.put("file", h.getFilename());
    m.put("type", h.getFileType() == null ? null : h.getFileType().getName());
    m.put("changed", h.hasChanged());
    m.put("active", h == active);
    return m;
  }

  private Map<String, Object> open(String file) throws Exception {
    String abs = absolute(file);
    IHopFileTypeHandler h = find(abs);
    if (h == null) {
      h = HopGui.getInstance().fileDelegate.fileOpen(abs);
    } else {
      HopGui.getExplorerPerspective().setActiveFileTypeHandler(h);
    }
    return Map.of("ok", true, "file", String.valueOf(h == null ? abs : h.getFilename()));
  }

  private Map<String, Object> activate(String file) {
    IHopFileTypeHandler h = requireOpen(file);
    HopGui.getExplorerPerspective().setActiveFileTypeHandler(h);
    return Map.of("ok", true, "file", String.valueOf(h.getFilename()));
  }

  private Map<String, Object> save(String file) throws Exception {
    IHopFileTypeHandler h = target(file);
    h.save();
    return Map.of("ok", true, "file", String.valueOf(h.getFilename()));
  }

  private Map<String, Object> close(String file, boolean force) {
    IHopFileTypeHandler h = target(file);
    String name = String.valueOf(h.getFilename());
    if (h.hasChanged() && !force) {
      throw new IllegalArgumentException("File has unsaved changes, save it first or pass force=true: " + name);
    }
    ExplorerPerspective ep = HopGui.getExplorerPerspective();
    if (h.hasChanged()) {
      ep.remove(h); // force: remove the tab without the save prompt
    } else {
      ep.setActiveFileTypeHandler(h);
      h.close();
    }
    return Map.of("ok", true, "file", name);
  }

  private Map<String, Object> act(String file, String action) {
    IHopFileTypeHandler h = target(file);
    HopGui.getExplorerPerspective().setActiveFileTypeHandler(h);
    switch (action) {
      case "reload" -> h.reload();
      case "start" -> h.start();
      case "stop" -> h.stop();
      case "preview" -> h.preview();
      default -> throw new IllegalArgumentException(action);
    }
    return Map.of("ok", true, "action", action, "file", String.valueOf(h.getFilename()));
  }

  /** Call the projects plugin through reflection (separate plugin classloader) to avoid a compile-time dependency. */
  private Map<String, Object> project(String name) throws Exception {
    Class<?> c = findClass("org.apache.hop.projects.gui.ProjectsGuiPlugin");
    Method m = c.getMethod("enableProject", String.class);
    m.invoke(null, name);
    return Map.of(
        "ok",
        true,
        "project",
        String.valueOf(HopGui.getInstance().getVariables().getVariable("HOP_PROJECT_NAME")));
  }

  // ---------------------------------------------------------------- helpers

  /**
   * Run in the GUI without the run configuration dialog. Mirrors the part of Hop 2.20's
   * HopGuiPipelineRunDelegate.executePipeline / HopGuiWorkflowRunDelegate.executeWorkflow
   * that runs after Launch is clicked; with body.dialog=true the original dialog is shown instead.
   */
  @SuppressWarnings("unchecked")
  private Map<String, Object> run(String file, Map<String, Object> body) throws Exception {
    IHopFileTypeHandler h = target(file);
    HopGui gui = HopGui.getInstance();
    gui.getExplorerPerspective().setActiveFileTypeHandler(h);

    if (Boolean.TRUE.equals(body.get("dialog"))) {
      h.start();
      return Map.of("ok", true, "file", String.valueOf(h.getFilename()), "dialog", true);
    }

    String runConfig = str(body.get("run_config"));
    if (runConfig == null || runConfig.isBlank()) {
      runConfig = "local";
    }
    String lv = str(body.getOrDefault("log_level", "Basic"));
    LogLevel level = LogLevel.BASIC;
    for (LogLevel l : LogLevel.values()) {
      if (l.name().equalsIgnoreCase(lv) || l.getCode().equalsIgnoreCase(lv)) {
        level = l;
        break;
      }
    }
    Map<String, String> params = new LinkedHashMap<>();
    if (body.get("params") instanceof Map<?, ?> pm) {
      pm.forEach((k, v) -> params.put(String.valueOf(k), v == null ? "" : String.valueOf(v)));
    }

    if (h instanceof HopGuiPipelineGraph g) {
      if (g.isRunning()) {
        throw new IllegalArgumentException("The pipeline is already running");
      }
      PipelineMeta meta = g.getPipelineMeta();
      meta.setMetadataProvider(gui.getMetadataProvider());
      PipelineExecutionConfiguration cfg =
          g.pipelineRunDelegate.getPipelineExecutionConfiguration();
      cfg.setVariablesMap(new java.util.HashMap<>(cfg.getVariablesMap()));
      cfg.getUsedVariables(g.getVariables(), meta);
      cfg.setLogLevel(level);
      cfg.setRunConfiguration(runConfig);
      cfg.setParametersMap(buildParams(meta.listParameters(), params));
      ExtensionPointHandler.callExtensionPoint(
          gui.getLog(), g.getVariables(),
          HopExtensionPoint.HopGuiPipelineExecutionConfiguration.id, cfg);
      g.pipelineLogDelegate.addPipelineLog();
      g.pipelineGridDelegate.addPipelineGrid();
      meta.setClearingLog(cfg.isClearingLog());
      ExtensionPointHandler.callExtensionPoint(
          gui.getLog(), g.getVariables(),
          HopExtensionPoint.HopGuiPipelineMetaExecutionStart.id, meta);
      g.start(cfg);
    } else if (h instanceof HopGuiWorkflowGraph g) {
      WorkflowMeta meta = g.getWorkflowMeta();
      WorkflowExecutionConfiguration cfg =
          g.workflowRunDelegate.getWorkflowExecutionConfiguration();
      cfg.setVariablesMap(new java.util.HashMap<>(cfg.getVariablesMap()));
      cfg.getUsedVariables(meta, gui.getVariables());
      cfg.setStartActionName(null);
      cfg.setLogLevel(level);
      cfg.setRunConfiguration(runConfig);
      cfg.setParametersMap(buildParams(meta.listParameters(), params));
      g.workflowLogDelegate.addWorkflowLog();
      ExtensionPointHandler.callExtensionPoint(
          gui.getLog(), g.getVariables(),
          HopExtensionPoint.HopGuiWorkflowExecutionConfiguration.id, cfg);
      g.start(cfg);
    } else {
      throw new IllegalArgumentException("The active tab is not a pipeline or workflow: " + h.getFilename());
    }
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("ok", true);
    m.put("file", String.valueOf(h.getFilename()));
    m.put("run_config", runConfig);
    m.put("log_level", level.getCode());
    m.put("params", params);
    return m;
  }

  /** Same as the dialog: list every declared parameter, leaving unset ones empty so their defaults are used. */
  private static Map<String, String> buildParams(String[] declared, Map<String, String> given) {
    Map<String, String> p = new LinkedHashMap<>();
    for (String n : declared) {
      p.put(n, given.getOrDefault(n, ""));
    }
    for (Map.Entry<String, String> e : given.entrySet()) {
      if (!p.containsKey(e.getKey())) {
        throw new IllegalArgumentException("Undeclared parameter: " + e.getKey());
      }
    }
    return p;
  }

  /** Read the state, per-component metrics and log tail of the last run in the GUI. */
  private Map<String, Object> runStatus(String file, int logLines) {
    IHopFileTypeHandler h = target(file);
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("ok", true);
    m.put("file", h.getFilename());
    String logChannelId = null;

    if (h instanceof HopGuiPipelineGraph g) {
      m.put("kind", "pipeline");
      IPipelineEngine<PipelineMeta> p = g.getPipeline();
      if (p == null) {
        m.put("state", "never_run");
        return m;
      }
      logChannelId = p.getLogChannelId();
      m.put("state", pipelineState(p));
      m.put("status", p.getStatusDescription());
      m.put("errors", p.getErrors());
      m.put("started", str(p.getExecutionStartDate()));
      m.put("ended", str(p.getExecutionEndDate()));
      List<Map<String, Object>> comps = new ArrayList<>();
      for (IEngineComponent c : p.getComponents()) {
        Map<String, Object> cm = new LinkedHashMap<>();
        cm.put("name", c.getName());
        cm.put("copy", c.getCopyNr());
        cm.put("status", c.getStatusDescription());
        cm.put("read", c.getLinesRead());
        cm.put("written", c.getLinesWritten());
        cm.put("input", c.getLinesInput());
        cm.put("output", c.getLinesOutput());
        cm.put("updated", c.getLinesUpdated());
        cm.put("rejected", c.getLinesRejected());
        cm.put("errors", c.getErrors());
        cm.put("duration_ms", c.getExecutionDuration());
        comps.add(cm);
      }
      m.put("components", comps);
    } else if (h instanceof HopGuiWorkflowGraph g) {
      m.put("kind", "workflow");
      IWorkflowEngine<WorkflowMeta> w = g.getWorkflow();
      if (w == null) {
        m.put("state", "never_run");
        return m;
      }
      logChannelId = w.getLogChannelId();
      String state =
          w.isActive() ? "running" : w.isStopped() ? "stopped" : w.isFinished() ? "finished" : "idle";
      m.put("state", state);
      m.put("status", w.getStatusDescription());
      Result r = w.getResult();
      if (r != null) {
        m.put("success", r.getResult());
        m.put("errors", r.getNrErrors());
        m.put("lines_read", r.getNrLinesRead());
        m.put("lines_written", r.getNrLinesWritten());
        m.put("lines_input", r.getNrLinesInput());
        m.put("lines_output", r.getNrLinesOutput());
        m.put("lines_rejected", r.getNrLinesRejected());
      }
    } else {
      throw new IllegalArgumentException("The active tab is not a pipeline or workflow: " + h.getFilename());
    }
    m.put("log", logTail(logChannelId, logLines));
    return m;
  }

  private static String pipelineState(IPipelineEngine<PipelineMeta> p) {
    if (p.isPaused()) {
      return "paused";
    }
    if (p.isRunning()) {
      return "running";
    }
    if (p.isStopped()) {
      return "stopped";
    }
    if (p.isFinished()) {
      return p.getErrors() > 0 ? "finished_with_errors" : "finished";
    }
    return "idle";
  }

  private static String logTail(String logChannelId, int lines) {
    if (logChannelId == null) {
      return "";
    }
    String text = HopLogStore.getAppender().getBuffer(logChannelId, false).toString();
    String[] all = text.split("\\R");
    int n = Math.max(1, Math.min(lines, 2000));
    if (all.length <= n) {
      return text;
    }
    return String.join("\n", java.util.Arrays.copyOfRange(all, all.length - n, all.length));
  }

  private IHopFileTypeHandler target(String file) {
    if (file == null || file.isBlank()) {
      IHopFileTypeHandler a = HopGui.getInstance().getActiveFileTypeHandler();
      if (isEmpty(a)) {
        throw new IllegalArgumentException("No file is open");
      }
      return a;
    }
    return requireOpen(file);
  }

  private IHopFileTypeHandler requireOpen(String file) {
    IHopFileTypeHandler h = find(absolute(file));
    if (h == null) {
      throw new IllegalArgumentException("File is not open in Hop GUI: " + file);
    }
    return h;
  }

  private IHopFileTypeHandler find(String abs) {
    ExplorerPerspective ep = HopGui.getExplorerPerspective();
    if (ep == null) {
      return null;
    }
    for (TabItemHandler t : ep.getItems()) {
      String f = t.getTypeHandler().getFilename();
      if (f != null && absolute(f).equals(abs)) {
        return t.getTypeHandler();
      }
    }
    return null;
  }

  private String absolute(String file) {
    String f = file;
    if (f.startsWith("file://")) {
      f = f.substring("file://".length());
    }
    if (!new File(f).isAbsolute()) {
      String home = HopGui.getInstance().getVariables().getVariable("PROJECT_HOME");
      if (home != null) {
        f = new File(home, f).getPath();
      }
    }
    try {
      return new File(f).getCanonicalPath();
    } catch (IOException e) {
      return new File(f).getAbsolutePath();
    }
  }

  private static boolean isEmpty(IHopFileTypeHandler h) {
    return h == null || h instanceof EmptyHopFileTypeHandler;
  }

  private static Class<?> findClass(String name) throws ClassNotFoundException {
    try {
      return Class.forName(name);
    } catch (ClassNotFoundException e) {
      PluginRegistry registry = PluginRegistry.getInstance();
      for (IPlugin p : registry.getPlugins(ExtensionPointPluginType.class)) {
        boolean isProjects =
            p.getClassMap().values().stream().anyMatch(v -> v.startsWith("org.apache.hop.projects."));
        if (!isProjects) {
          continue;
        }
        try {
          return Class.forName(name, true, registry.getClassLoader(p));
        } catch (Exception ignore) {
          // try next
        }
      }
      throw e;
    }
  }

  private static String str(Object o) {
    return o == null ? null : o.toString();
  }

  private static String required(String v, String name) {
    if (v == null || v.isBlank()) {
      throw new IllegalArgumentException("Missing parameter: " + name);
    }
    return v;
  }

  private static int parsePort(String s, int def) {
    try {
      return s == null ? def : Integer.parseInt(s.trim());
    } catch (NumberFormatException e) {
      return def;
    }
  }

  private void writeInfoFile() throws IOException {
    File f = new File(System.getProperty("user.home"), ".hop-gui-remote.json");
    Map<String, Object> info = new LinkedHashMap<>();
    info.put("url", "http://127.0.0.1:" + server.getAddress().getPort());
    info.put("token", token);
    info.put("pid", ProcessHandle.current().pid());
    Files.writeString(f.toPath(), MAPPER.writeValueAsString(info));
    try {
      Files.setPosixFilePermissions(f.toPath(), PosixFilePermissions.fromString("rw-------"));
    } catch (UnsupportedOperationException ignore) {
      // non-posix fs
    }
    f.deleteOnExit();
  }
}
