// Minimal browser-extension API adapter used only by the Android WebView build.
const messageListeners = [];
const STORAGE_PREFIX = "msd_android_";

const browser = {
  runtime: {
    onMessage: {
      addListener(listener) {
        if (typeof listener === "function" && !messageListeners.includes(listener)) {
          messageListeners.push(listener);
        }
      }
    },
    sendMessage(message) {
      try {
        if (message && typeof message === "object" && message.message &&
            window.AndroidBridge && typeof window.AndroidBridge.onProgress === "function") {
          window.AndroidBridge.onProgress(
            String(message.message),
            Boolean(message.loading),
            Boolean(message.reset)
          );
        }
      } catch (error) {
        console.warn("[msd] Could not send Android progress update", error);
      }
      return Promise.resolve(undefined);
    }
  },
  storage: {
    local: {
      async get(key) {
        const result = {};
        const keys = Array.isArray(key) ? key : [key];
        for (const item of keys) {
          try {
            const value = localStorage.getItem(STORAGE_PREFIX + item);
            result[item] = value === null ? undefined : JSON.parse(value);
          } catch (_) {
            result[item] = undefined;
          }
        }
        return result;
      },
      async set(values) {
        for (const [key, value] of Object.entries(values || {})) {
          try {
            localStorage.setItem(STORAGE_PREFIX + key, JSON.stringify(value));
          } catch (error) {
            console.warn("[msd] Could not persist local setting", error);
          }
        }
      }
    }
  }
};

const dispatchMessage = (message) => {
  for (const listener of [...messageListeners]) {
    try {
      listener(message, {}, () => {});
    } catch (error) {
      console.error("[msd] Android message listener failed", error);
    }
  }
};

window.MuseScoreDownloader = window.MuseScoreDownloader || {};
window.MuseScoreDownloader.request = async (request) => {
  for (const listener of [...messageListeners]) {
    try {
      const result = listener(request, {}, () => {});
      if (result !== undefined) {
        return await result;
      }
    } catch (error) {
      throw error;
    }
  }
  throw new Error("MuseScore Downloader is not ready on this page.");
};
window.MuseScoreDownloader.acceptToken = (key, token) => {
  if (key && token) {
    dispatchMessage({ scoreData: [String(key), String(token)] });
  }
};
window.MuseScoreDownloader.acceptTokens = (tokens) => {
  if (Array.isArray(tokens)) {
    for (const item of tokens) {
      if (Array.isArray(item) && item.length >= 2) {
        window.MuseScoreDownloader.acceptToken(item[0], item[1]);
      }
    }
  }
};

export default browser;
