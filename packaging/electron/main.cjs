"use strict";

const { app, BrowserWindow, dialog } = require("electron");
const { spawn } = require("node:child_process");
const { existsSync, readFileSync } = require("node:fs");
const path = require("node:path");
const { createInterface } = require("node:readline");
const { parseEnv } = require("node:util");
const packageInfo = require("./package.json");

let backend;
let mainWindow;
let stopping = false;

function startWorkbench(cloudUrl, allowHttp) {
    let dataRoot = app.getPath("userData");
    if (process.env.LOCALAPPDATA) {
        dataRoot = path.join(process.env.LOCALAPPDATA, "SlideBranch");
    }
    const java = path.join(process.resourcesPath, "runtime", "bin", "java.exe");
    const jar = path.join(process.resourcesPath, "slidebranch.jar");
    backend = spawn(java, ["-jar", jar, "--exit-on-stdin-close"], {
        windowsHide: true,
        stdio: ["pipe", "pipe", "pipe"],
        env: {
            ...process.env,
            SLIDEBRANCH_BIND: "127.0.0.1",
            SLIDEBRANCH_PORT: process.env.SLIDEBRANCH_PORT || "0",
            SLIDEBRANCH_DATA: process.env.SLIDEBRANCH_DATA || path.join(dataRoot, "data"),
            SLIDEBRANCH_CLOUD_URL: cloudUrl,
            SLIDEBRANCH_CLOUD_ALLOW_HTTP: allowHttp,
        },
    });
    backend.stdin.on("error", (error) => {
        if (error.code !== "EPIPE") {
            console.error(error.message);
        }
    });
    let stderr = "";
    backend.stderr.setEncoding("utf8");
    backend.stderr.on("data", (chunk) => {
        stderr = (stderr + chunk).slice(-4000);
    });

    return new Promise((resolve, reject) => {
        let ready = false;
        const timeout = setTimeout(() => {
            reject(new Error("等待本地工作台启动超时。"));
        }, 30000);
        backend.once("error", (error) => {
            clearTimeout(timeout);
            reject(error);
        });
        backend.once("close", (code) => {
            clearTimeout(timeout);
            if (!ready) {
                reject(new Error(stderr.trim() || `工作台退出，代码 ${code}。`));
                return;
            }
            if (!stopping) {
                dialog.showErrorBox("SlideBranch", stderr.trim() || `工作台退出，代码 ${code}。`);
                app.quit();
            }
        });
        const lines = createInterface({ input: backend.stdout });
        lines.on("line", (line) => {
            const match = /^SlideBranch (http:\/\/127\.0\.0\.1:[0-9]+) \[[^\]]+\]$/.exec(line.trim());
            if (match) {
                ready = true;
                clearTimeout(timeout);
                resolve(match[1]);
            }
        });
    });
}

function restrictNavigation(contents, allowedOrigins) {
    function checkDestination(event) {
        if (!allowedOrigins.has(new URL(event.url).origin)) {
            event.preventDefault();
        }
    }

    contents.on("will-navigate", checkDestination);
    contents.on("will-redirect", checkDestination);
}

async function openWorkbench() {
    const configFile = path.join(path.dirname(process.execPath), "slidebranch-cloud.env");
    let config = {};
    if (existsSync(configFile)) {
        config = parseEnv(readFileSync(configFile, "utf8"));
    }
    const cloudUrl = process.env.SLIDEBRANCH_CLOUD_URL?.trim() || process.env.SLIDEBRANCH_CLOUD_ORIGIN?.trim()
        || config.SLIDEBRANCH_CLOUD_ORIGIN?.trim() || packageInfo.cloudUrl || "";
    const allowHttp = process.env.SLIDEBRANCH_CLOUD_ALLOW_HTTP?.trim()
        || config.SLIDEBRANCH_CLOUD_ALLOW_HTTP?.trim() || "false";
    const address = await startWorkbench(cloudUrl, allowHttp);
    const workbenchOrigin = new URL(address).origin;
    const loginOrigins = new Set([workbenchOrigin]);
    if (cloudUrl) {
        loginOrigins.add(new URL(cloudUrl).origin);
    }

    mainWindow = new BrowserWindow({
        width: 1440,
        height: 900,
        show: false,
        autoHideMenuBar: true,
        webPreferences: {
            nodeIntegration: false,
            contextIsolation: true,
            sandbox: true,
        },
    });
    restrictNavigation(mainWindow.webContents, new Set([workbenchOrigin]));
    mainWindow.webContents.setWindowOpenHandler(({ url }) => {
        if (url === "about:blank" && cloudUrl) {
            return { action: "allow" };
        }
        return { action: "deny" };
    });
    mainWindow.webContents.on("did-create-window", (popup) => {
        restrictNavigation(popup.webContents, loginOrigins);
        popup.webContents.setWindowOpenHandler(() => {
            return { action: "deny" };
        });
    });
    await mainWindow.loadURL(address);
    mainWindow.show();
}

if (!app.requestSingleInstanceLock()) {
    app.quit();
} else {
    app.on("second-instance", () => {
        if (mainWindow && !mainWindow.isDestroyed()) {
            if (mainWindow.isMinimized()) {
                mainWindow.restore();
            }
            mainWindow.focus();
        }
    });

    app.on("window-all-closed", () => {
        app.quit();
    });

    app.on("before-quit", (event) => {
        if (!backend?.pid || backend.exitCode !== null || backend.signalCode !== null) {
            return;
        }
        event.preventDefault();
        if (stopping) {
            return;
        }
        stopping = true;
        const timeout = setTimeout(() => {
            backend.kill();
        }, 5000);
        backend.once("exit", () => {
            clearTimeout(timeout);
            app.quit();
        });
        backend.stdin.end();
    });

    app.whenReady().then(openWorkbench).catch((error) => {
        dialog.showErrorBox("SlideBranch 启动失败", error.message);
        app.quit();
    });
}
