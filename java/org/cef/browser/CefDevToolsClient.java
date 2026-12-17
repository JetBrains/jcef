// Copyright (c) 2024 The Chromium Embedded Framework Authors. All rights
// reserved. Use of this source code is governed by a BSD-style license that
// can be found in the LICENSE file.

package org.cef.browser;

import com.jetbrains.cef.remote.browser.RemoteBrowser;

import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

public class CefDevToolsClient implements AutoCloseable {
    private final Map<Integer, CompletableFuture<String>> queuedCommands_ =
            Collections.synchronizedMap(new HashMap<>());
    private final Set<EventListener> eventListeners_ =
            Collections.synchronizedSet(new LinkedHashSet<>());
    private CefRegistration registration_;
    private final CefBrowser browser_;

    /**
     * Use {@link CefBrowser#getDevToolsClient()} to get an instance of this class.
     */
    public CefDevToolsClient(CefBrowser browser) {
        this.browser_ = browser;

        CefDevToolsMessageObserver observer = new CefDevToolsMessageObserver() {
            @Override
            public void onDevToolsMethodResult(
                    CefBrowser browser, int messageId, boolean success, String result) {
                onQueuedCommandResult(messageId, success, result);
            }

            @Override
            public void onDevToolsEvent(CefBrowser browser, String method, String parameters) {
                for (EventListener eventListener : eventListeners_) {
                    eventListener.onEvent(method, parameters);
                }
            }
        };
        if (browser instanceof CefBrowser_N)
            registration_ = ((CefBrowser_N)browser).addDevToolsMessageObserver(observer);
        else if (browser instanceof RemoteBrowser)
            registration_ = ((RemoteBrowser)browser).addDevToolsMessageObserver(observer);
        else
            throw new IllegalArgumentException("Unsupported browser type: " + browser);
    }

    @Override
    public void close() {
        queuedCommands_.clear();
        eventListeners_.clear();
        registration_ = null;
    }

    public boolean isClosed() {
        return registration_ == null;
    }

    /**
     * The result and the message id of a method come on different paths, in either order.
     * The first of the two puts an entry for the id: the completed result, or the future that waits for it.
     * The second takes the entry out, so no entry stays after both came.
     */
    private void onQueuedCommandResult(Integer messageId, boolean success, String result) {
        CompletableFuture<String> future;
        synchronized (queuedCommands_) {
            future = queuedCommands_.remove(messageId);
            if (future == null) {
                future = new CompletableFuture<>();
                queuedCommands_.put(messageId, future);
            }
        }
        // Complete outside the lock: the dependents of a waiting future run in this call.
        if (success) {
            future.complete(result);
        } else {
            future.completeExceptionally(new DevToolsException("DevTools method failed", result));
        }
    }

    private CompletableFuture<String> takeQueuedCommand(Integer messageId) {
        synchronized (queuedCommands_) {
            CompletableFuture<String> completed = queuedCommands_.remove(messageId);
            if (completed != null) return completed;
            CompletableFuture<String> waiting = new CompletableFuture<>();
            queuedCommands_.put(messageId, waiting);
            return waiting;
        }
    }

    /**
     * Execute a method call over the DevTools protocol. See the <a
     * href=https://chromedevtools.github.io/devtools-protocol/> DevTools protocol documentation</a>
     * for details of supported methods and the expected syntax for parameters.
     *
     * <p>If an error occurs the returned future is completed exceptionally, otherwise its value is
     * asynchronously set to the method result.
     *
     * <p>Call {@link #addEventListener(String, EventListener)} to subscribe to events.
     *
     * @param method the method name
     * @return return a future with the method result if the method was executed successfully
     */
    public CompletableFuture<String> executeDevToolsMethod(String method) {
        return executeDevToolsMethod(method, null);
    }

    /**
     * Execute a method call over the DevTools protocol. See the <a
     * href=https://chromedevtools.github.io/devtools-protocol/> DevTools protocol documentation</a>
     * for details of supported methods and the expected syntax for parameters.
     *
     * <p>If an error occurs the returned future is completed exceptionally, otherwise its value is
     * asynchronously set to the method result.
     *
     * <p>Call {@link #addEventListener(String, EventListener)} to subscribe to events.
     *
     * @param method the method name
     * @param parametersAsJson JSON object with parameters, or null if no parameters are needed
     * @return return a future with the method result if the method was executed successfully
     */
    public CompletableFuture<String> executeDevToolsMethod(String method, String parametersAsJson) {
        if (isClosed()) {
            CompletableFuture<String> future = new CompletableFuture<>();
            future.completeExceptionally(new DevToolsException("Client is closed"));
            return future;
        }

        if (browser_ instanceof CefBrowser_N)
            return ((CefBrowser_N)browser_).executeDevToolsMethod(method, parametersAsJson).thenCompose(this::takeQueuedCommand);
        if (browser_ instanceof RemoteBrowser)
            return ((RemoteBrowser)browser_).executeDevToolsMethod(method, parametersAsJson).thenCompose(this::takeQueuedCommand);
        throw new IllegalArgumentException("Unsupported browser type: " + browser_);
    }

    /**
     * Add an event listener for DevTools protocol events. Events by default are disabled
     * and need to be enabled on a per domain basis, e.g. by sending Network.enable to enable
     * network related events.
     *
     * @param eventListener the listener to add
     */
    public void addEventListener(EventListener eventListener) {
        eventListeners_.add(eventListener);
    }

    /**
     * Remove an event listener for DevTools protocol events.
     *
     * @param eventListener the listener to remove
     */
    public void removeEventListener(EventListener eventListener) {
        eventListeners_.remove(eventListener);
    }

    public interface EventListener {
        /**
         * Method that will be called on receipt of an event.
         * @param eventName the event name
         * @param messageAsJson JSON object with the event message
         */
        void onEvent(String eventName, String messageAsJson);
    }

    public static final class DevToolsException extends Exception {
        private static final long serialVersionUID = 3952948449841375372L;

        private final String json_;

        public DevToolsException(String message) {
            this(message, null);
        }

        public DevToolsException(String message, String json) {
            super(message);
            this.json_ = json;
        }

        public DevToolsException(String message, String json, Throwable throwable) {
            super(message, throwable);
            this.json_ = json;
        }

        @Override
        public String getMessage() {
            String message = super.getMessage();
            if (json_ != null) message += ": " + json_;
            return message;
        }

        /**
         * JSON object with the error details that were passed back by the DevTools
         * host, or null if no further details are available.
         */
        public String getJson() {
            return json_;
        }
    }
}
