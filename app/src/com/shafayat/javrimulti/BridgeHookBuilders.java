package com.shafayat.javrimulti;

import org.json.JSONObject;

/** v53 architecture seam: bridge/hook JS builders extracted from
 *  BaseSlotActivity. The shim is honest: send() returns false
 *  when the native object is absent (v52 root — a silent throw
 *  swallowed download taps). Token is per-process, origin is
 *  re-checked in JS so a raced navigation cannot plant it. */
public final class BridgeHookBuilders {
    private BridgeHookBuilders() { }

    public static final String[] BRIDGE_METHODS = {
        "onAnimChunk", "onIdentity", "onAvatar", "requestDownload",
        "requestDownload2", "onDownloadTap", "onDownloadLayer",
        "onDownloadLog", "onDownloadLayersFailed", "onDownloadChunk",
        "onDownloadDone", "onDownloadFail", "onMuseWebEvent"
    };

    public static String bridgeShimJs(String token) {
        V53.countBridgeBuild();
        StringBuilder methods = new StringBuilder();
        for (int i = 0; i < BRIDGE_METHODS.length; i++) {
            if (i > 0) methods.append(',');
            methods.append(JSONObject.quote(BRIDGE_METHODS[i]));
        }
        return "(function(){"
            + "if(location.protocol!=='https:'"
            + "||location.hostname!=='muse.ai')return;"
            + "if(window.ZnodeBridge&&window.ZnodeBridge.__znode"
            + "&&window.ZnodeBridge.onMuseWebEvent)return;"
            + "var T=" + JSONObject.quote(token == null ? "" : token) + ";"
            + "function send(m,args){"
            + "if(!window.ZnodeBridgeNative)return false;"
            + "try{window.ZnodeBridgeNative.postMessage("
            + "JSON.stringify({t:T,m:m,a:args}));return true;}"
            + "catch(e){return false;}}"
            + "var B={__znode:1};"
            + "[" + methods + "].forEach(function(m){"
            + "B[m]=function(){return send(m,"
            + "[].slice.call(arguments));};});"
            + "window.ZnodeBridge=B;"
            + "})();";
    }
}
