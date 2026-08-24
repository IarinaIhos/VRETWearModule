// electron.vite.config.ts
import { resolve } from "path";
import { defineConfig, externalizeDepsPlugin } from "electron-vite";
import react from "@vitejs/plugin-react";
var electron_vite_config_default = defineConfig({
  main: {
    plugins: [externalizeDepsPlugin()]
  },
  preload: {
    plugins: [externalizeDepsPlugin()],
    build: {
      rollupOptions: {
        // A sandboxed preload must be CommonJS — Electron will not load an ES module there.
        // With "type": "module" in package.json a .js file would be treated as ESM, so the
        // extension has to be .cjs for Node to read it the way Electron needs.
        output: { format: "cjs", entryFileNames: "index.cjs" }
      }
    }
  },
  renderer: {
    resolve: {
      alias: {
        "@domain": resolve("src/renderer/src/domain"),
        "@application": resolve("src/renderer/src/application"),
        "@infrastructure": resolve("src/renderer/src/infrastructure"),
        "@presentation": resolve("src/renderer/src/presentation")
      }
    },
    plugins: [react()]
  }
});
export {
  electron_vite_config_default as default
};
