/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements. See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0.
 */

package org.apache.hop.guiremote;

import org.apache.hop.core.exception.HopException;
import org.apache.hop.core.extension.ExtensionPoint;
import org.apache.hop.core.extension.IExtensionPoint;
import org.apache.hop.core.gui.plugin.GuiPlugin;
import org.apache.hop.core.logging.ILogChannel;
import org.apache.hop.core.variables.IVariables;

/**
 * Hop GUI Remote: starts a local remote-control HTTP service (127.0.0.1 + token) when Hop GUI starts,
 * so the apache-hop MCP server can control the GUI.
 *
 * <p>The same class is registered as two plugin types so it is easy to find in the Plugin Explorer:
 *
 * <ul>
 *   <li>Extension point (does the actual work): hooked on HopGuiStart, runs when the GUI starts
 *   <li>GUI plugin: only lists it as "Hop GUI Remote" among the GUI plugins; it has no UI elements
 * </ul>
 */
@ExtensionPoint(
    id = "HopGuiRemote",
    extensionPointId = "HopGuiStart",
    description =
        "Hop GUI Remote: local HTTP API (127.0.0.1, token in ~/.hop-gui-remote.json) that lets"
            + " the apache-hop MCP server open, run and inspect pipelines/workflows in Hop GUI")
@GuiPlugin(
    id = "HopGuiRemote",
    name = "Hop GUI Remote",
    description =
        "Remote control API for Hop GUI used by the apache-hop MCP server"
            + " (disable with HOP_GUI_REMOTE_ENABLED=false)")
public class HopGuiRemoteStart implements IExtensionPoint<Object> {

  @Override
  public void callExtensionPoint(ILogChannel log, IVariables variables, Object object)
      throws HopException {
    if ("false".equalsIgnoreCase(System.getenv("HOP_GUI_REMOTE_ENABLED"))) {
      log.logBasic("Hop GUI remote is disabled (HOP_GUI_REMOTE_ENABLED=false)");
      return;
    }
    try {
      HopGuiRemoteServer.getInstance().start(log);
    } catch (Exception e) {
      // never block the normal GUI startup
      log.logError("Unable to start Hop GUI remote API", e);
    }
  }
}
