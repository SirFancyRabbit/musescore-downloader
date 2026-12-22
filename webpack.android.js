const path = require("path");

module.exports = {
  mode: "production",
  target: "web",
  entry: path.resolve(__dirname, "src/android/index.js"),
  output: {
    filename: "musescore-downloader.js",
    path: path.resolve(__dirname, "android-app/app/src/main/assets"),
    clean: false,
    iife: true
  },
  resolve: {
    extensions: [".js"],
    alias: {
      "webextension-polyfill$": path.resolve(__dirname, "src/android/browserStub.js")
    }
  },
  module: {
    rules: [
      {
        test: /\.js$/,
        exclude: /node_modules/,
        use: {
          loader: "babel-loader",
          options: {
            presets: ["@babel/preset-env"]
          }
        }
      }
    ]
  },
  optimization: {
    minimize: true
  },
  devtool: false
};
