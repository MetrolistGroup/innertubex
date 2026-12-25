package com.metrolist.innertubex.extraction.potoken

/**
 * A browser page that can run BotGuard, such as a hidden WebView. BotGuard fingerprints the engine, so a plain
 * JavaScript interpreter does not work, and requests must carry the user agent of the engine that really runs.
 *
 * The page must be on the origin `https://www.youtube.com` and have run [PAGE_BOUND_PO_TOKEN_SCRIPT]. Loading
 * [PAGE_BOUND_PO_TOKEN_ORIGIN_URL] with the script injected at document start does both.
 */
public interface PageBoundPoTokenJavaScriptRuntime {
    public val available: Boolean

    /** False only when the runtime can never become [available]. Must not load a native WebView to find out. */
    public val potentiallyAvailable: Boolean
        get() = available

    /** Changes when the page reloads, because minters built on the earlier page stop working. */
    public val pageGeneration: Long
        get() = 0L

    /** Runs [script] and returns the string it evaluates to. Does not wait for promises. */
    public suspend fun evaluate(script: String): String

    /** Drops BotGuard state. Evaluating [PAGE_BOUND_PO_TOKEN_RESET_SCRIPT] does this without a reload. */
    public suspend fun reset()
}

/** A small page on YouTube's origin without scripts or a content security policy of its own. */
public const val PAGE_BOUND_PO_TOKEN_ORIGIN_URL: String = "https://www.youtube.com/robots.txt"

public const val PAGE_BOUND_PO_TOKEN_RESET_SCRIPT: String =
    """
    globalThis.bgVmFunctions = null;
    globalThis.poTokenMinter = null;
    delete globalThis.__innertubexSignalOutput;
    delete globalThis.__innertubexSnapshot;
    delete globalThis.__innertubexMinter;
    delete globalThis.__innertubexToken;
    "reset";
    """

/** Defines the functions that [PageBoundPoTokenMinter] calls. */
public const val PAGE_BOUND_PO_TOKEN_SCRIPT: String =
    """
    var bgVmFunctions = null;
    var poTokenMinter = null;
    function loadBotGuard(challengeData) {
      var bgVm = window[challengeData.globalName];
      bgVmFunctions = null;
      if (!bgVm || !bgVm.a) throw new Error("BotGuard VM is unavailable");
      var vmLoad = bgVm.a(challengeData.program, function(asyncSnapshotFunction, shutdownFunction, passEventFunction, checkCameraFunction) {
        bgVmFunctions = { asyncSnapshotFunction: asyncSnapshotFunction, shutdownFunction: shutdownFunction,
          passEventFunction: passEventFunction, checkCameraFunction: checkCameraFunction };
      }, true, undefined, function() {}, [[], []], undefined, false,
        [function() {}, function() {}, function() {}, function() {}, function() {}]);
      return Promise.resolve(vmLoad).then(function() {
        return new Promise(function(resolve, reject) {
          var attempts = 0;
          var interval = setInterval(function() {
            if (bgVmFunctions && bgVmFunctions.asyncSnapshotFunction) { clearInterval(interval); resolve(bgVmFunctions); }
            else if (++attempts >= 10000) { clearInterval(interval); reject(new Error("Timed out waiting for BotGuard snapshot")); }
          }, 1);
        });
      });
    }
    function snapshot(vmFunctions, webPoSignalOutput) {
      return new Promise(function(resolve, reject) {
        try { vmFunctions.asyncSnapshotFunction(function(response) { resolve(response); },
          [undefined, undefined, webPoSignalOutput, undefined]); } catch (error) { reject(error); }
      });
    }
    function runBotGuard(challengeData) {
      var interpreter = challengeData.interpreterJavascript.privateDoNotAccessOrElseSafeScriptWrappedValue;
      if (!interpreter) throw new Error("BotGuard interpreter is unavailable");
      new Function(interpreter)();
      var webPoSignalOutput = [];
      return loadBotGuard({ globalName: challengeData.globalName, program: challengeData.program })
        .then(function(vmFunctions) { return snapshot(vmFunctions, webPoSignalOutput); })
        .then(function(response) { return { webPoSignalOutput: webPoSignalOutput, botguardResponse: response }; });
    }
    async function createPoTokenMinter(webPoSignalOutput, integrityToken) {
      var getMinter = webPoSignalOutput[0];
      if (typeof getMinter !== "function") throw new Error("BotGuard minter factory is unavailable");
      poTokenMinter = await getMinter(integrityToken);
      if (typeof poTokenMinter !== "function") throw new Error("BotGuard minter is unavailable");
    }
    async function obtainPoToken(identifier) {
      if (!poTokenMinter) throw new Error("BotGuard minter has not been initialized");
      var result = await poTokenMinter(identifier);
      if (!(result instanceof Uint8Array)) throw new Error("BotGuard returned an invalid token");
      return result;
    }
    """
