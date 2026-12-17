"use strict";

const cloudDialog = $("cloud-dialog");
const cloudAccountDialog = $("cloud-account-dialog");
const cloudAccountButton = $("cloud-account-button");
const cloudUploadDialog = $("cloud-upload-dialog");
const cloudLoginButtons = [$("cloud-login"), $("cloud-account-login")];
const cloudLogoutButtons = [$("cloud-logout"), $("cloud-account-logout")];
const cloudLoginTime = 15 * 60 * 1000;
const cloudUploadLimit = 20 * 1024 * 1024;
let cloudStatus = { configured: false, user: null, login_available: false, local: true };
let cloudLoginInProgress = false;
let cloudGalleryRequest = 0;
let cloudUploadNode = null;

function renderCloudAccount() {
    const { configured, user, login_available: loginAvailable } = cloudStatus;
    document.documentElement.dataset.cloudConfigured = String(configured);
    for (const button of cloudLoginButtons) {
        button.hidden = !loginAvailable || Boolean(user);
        button.disabled = cloudLoginInProgress;
    }
    for (const button of cloudLogoutButtons) {
        button.hidden = !user;
    }
    $("cloud-gallery-tools").hidden = !configured;
    $("cloud-upload").hidden = !user;
    $("open-admin").hidden = !user?.admin;
    const adminLabel = user?.admin ? "管理后台" : "管理员登录";
    $("admin-entry").querySelector(".label").textContent = adminLabel;
    $("admin-entry").title = adminLabel;
    $("admin-entry").setAttribute("aria-label", adminLabel);
    $("admin-switch").hidden = !user || user.admin;
    $("admin-verify").hidden = Boolean(user) || !loginAvailable;
    $("admin-verify").disabled = cloudLoginInProgress;
    if (!user?.admin) $("admin-panel").close();
    $("settings-button").hidden = !cloudStatus.local;

    let label = "邮箱登录";
    let accountMessage = "用邮箱接收 6 位验证码。首次验证后提交注册申请，审核通过后可登录。";
    let galleryMessage = "访客可浏览图片，登录后可以上传。";
    if (!configured) {
        accountMessage = "尚未连接账号服务。请配置 slidebranch.json 并重新启动。";
        galleryMessage = "此工作台还未配置云端地址。";
    } else if (user) {
        label = "已登录";
        accountMessage = "已登录：" + user.email;
        galleryMessage = accountMessage;
    } else if (cloudLoginInProgress) {
        accountMessage = "请在新窗口输入验证码，验证成功后点「返回工作台」。";
        galleryMessage = accountMessage;
    } else if (!loginAvailable) {
        if (cloudStatus.local) {
            accountMessage = "请使用工作台显示的本机地址登录。";
        } else {
            accountMessage = "请让项目主机配置队友可以访问的云服务。";
        }
        galleryMessage = "访客可浏览图片。" + accountMessage;
    }
    $("admin-login-notice").textContent = user && !user.admin
        ? "当前邮箱没有管理员权限。请先退出，再使用管理员邮箱登录。"
        : !user && loginAvailable && !cloudLoginInProgress
            ? "请使用云端配置的管理员邮箱接收验证码。验证成功后将打开审核与日志。"
            : accountMessage;
    cloudAccountButton.dataset.signedIn = String(Boolean(user));
    cloudAccountButton.querySelector(".label").textContent = label;
    cloudAccountButton.setAttribute("aria-label", label);
    cloudAccountButton.title = label;
    $("cloud-sign-in-status").textContent = accountMessage;
    $("cloud-account-status").textContent = galleryMessage;
}

async function refreshCloudStatus() {
    setCloudStatus(await api("/cloud/status"));
}

function setCloudStatus(status) {
    const previous = cloudStatus.user?.email;
    cloudStatus = status;
    renderCloudAccount();
    if (previous !== status.user?.email) {
        document.dispatchEvent(new Event("slidebranch-cloud-session"));
    }
}

async function openCloudAccount() {
    if (!cloudAccountDialog.open) {
        cloudAccountDialog.showModal();
    }
    try {
        await refreshCloudStatus();
    } catch (error) {
        $("cloud-sign-in-status").textContent = error.message;
    }
}

function showCloudLoginError(message) {
    if ($("admin-login-dialog").open) {
        $("admin-login-notice").textContent = message;
        return;
    }
    $("cloud-sign-in-status").textContent = message;
    $("cloud-account-status").textContent = message;
    if (!cloudAccountDialog.open && !cloudDialog.open) {
        toast(message, "error");
    }
}

async function openCloudGallery() {
    if (!cloudDialog.open) {
        cloudDialog.showModal();
    }
    $("cloud-account-status").textContent = "正在读取云端账号…";
    try {
        await refreshCloudStatus();
        await loadCloudGallery();
    } catch (error) {
        $("cloud-account-status").textContent = error.message;
    }
}

async function waitForCloudLogin(popup) {
    const deadline = Date.now() + cloudLoginTime;
    while (Date.now() < deadline) {
        await new Promise((resolve) => {
            window.setTimeout(resolve, 1000);
        });
        const closed = popup.closed;
        const status = await api("/cloud/status");
        if (status.user) {
            setCloudStatus(status);
            return;
        }
        if (closed) {
            throw new Error("登录窗口已关闭。可以重新登录。");
        }
    }
    throw new Error("登录已超时，请重新登录。");
}

async function signInToCloud() {
    const popup = window.open("about:blank", "_blank", "popup,width=540,height=690");
    if (!popup) {
        showCloudLoginError("浏览器拦截了登录窗口。请允许弹出窗口后重试。");
        return;
    }
    popup.opener = null;
    cloudLoginInProgress = true;
    renderCloudAccount();
    let failure;
    try {
        const { url } = await api("/cloud/login", "POST", {});
        if (popup.closed) {
            throw new Error("登录窗口已关闭。可以重新登录。");
        }
        popup.location.replace(url);
        await waitForCloudLogin(popup);
        if (cloudDialog.open) {
            void loadCloudGallery();
        }
    } catch (error) {
        failure = error;
    } finally {
        popup.close();
        cloudLoginInProgress = false;
        renderCloudAccount();
    }
    if (failure) {
        showCloudLoginError(failure.message);
    }
}

async function signOutOfCloud() {
    for (const button of cloudLogoutButtons) {
        button.disabled = true;
    }
    let revoked;
    try {
        const result = await api("/cloud/logout", "POST", {});
        revoked = result.cloud_revoked;
    } catch (error) {
        await refreshCloudStatus().catch(() => {
            renderCloudAccount();
        });
        showCloudLoginError(error.message);
        return;
    } finally {
        for (const button of cloudLogoutButtons) {
            button.disabled = false;
        }
    }
    setCloudStatus({ ...cloudStatus, user: null });
    if (!revoked) {
        showCloudLoginError("已退出当前工作台。暂时无法确认云端会话已撤销。");
    }
    if (cloudDialog.open) {
        await loadCloudGallery();
    }
}

async function loadCloudGallery(page = 1) {
    const list = $("cloud-gallery");
    const status = $("cloud-gallery-status");
    const pager = $("cloud-more");
    const request = ++cloudGalleryRequest;
    list.replaceChildren();
    pager.hidden = true;
    if (!cloudStatus.configured) {
        status.textContent = "";
        return;
    }
    const q = $("cloud-search").value.trim();
    status.textContent = "正在加载云端图片…";
    try {
        const {items, pages} = await api("/cloud/gallery?" + new URLSearchParams({q, page}));
        if (request !== cloudGalleryRequest) return;
        if (!items.length && page > 1) return loadCloudGallery();
        for (const item of items) list.append(cloudGalleryCard(item));
        renderPager(pager, page, pages, next => loadCloudGallery(next));
        status.textContent = items.length ? "" : q ? "没有符合条件的图片。" : "还没有人分享参考图。";
    } catch (error) {
        if (request === cloudGalleryRequest) status.textContent = error.message;
    }
}

function cloudGalleryCard(item) {
    const path = "/cloud/gallery/" + encodeURIComponent(item.id);
    const card = element("article", undefined, "cloud-card");
    const preview = element("a", undefined, "cloud-card-preview");
    preview.href = "/api" + path + "/image";
    preview.target = "_blank";
    preview.rel = "noopener";
    preview.setAttribute("aria-label", "在新窗口打开「" + item.name + "」原图");
    const image = element("img");
    image.src = "/api" + path + "/thumbnail";
    image.alt = "";
    image.loading = "lazy";
    image.decoding = "async";
    preview.append(image);

    const info = element("div", undefined, "cloud-card-info");
    const name = element("h3", item.name);
    const size = element("p", item.width + " × " + item.height, "muted");
    info.append(name, size);
    if (item.tags?.length) {
        info.append(element("p", item.tags.join(" · "), "muted"));
    }

    const actions = element("div", undefined, "cloud-card-actions");
    const save = button("保存到本地素材库", () => importCloudImage(path, save), "ghost", false, "download");
    actions.append(save);
    if (item.can_delete) {
        const remove = button("撤回", () => removeCloudImage(path, item.name, remove), "ghost danger", false, "trash");
        actions.append(remove);
    }
    card.append(preview, info, actions);
    return card;
}

async function importCloudImage(path, save) {
    setPending(save, true);
    try {
        await api(path + "/import", "POST", {});
        save.removeAttribute("aria-busy");
        save.querySelector(".label").textContent = "已保存到本地";
        toast("图片已保存到本地素材库。");
        if (state.library.open) {
            void loadLibrary().catch((error) => {
                toast(error.message, "error");
            });
        }
    } catch (error) {
        setPending(save, false);
        toast(error.message, "error");
    }
}

async function removeCloudImage(path, name, remove) {
    const message = "撤回「" + name + "」后，其他人将无法在云端图库浏览它。已保存的本地图片仍可使用。";
    if (!await confirmAction("撤回云端分享？", message, "撤回分享")) {
        return;
    }
    setPending(remove, true);
    try {
        await api(path, "DELETE");
        toast("图片已从云端图库撤回。");
        await loadCloudGallery();
    } catch (error) {
        toast(error.message, "error");
    } finally {
        setPending(remove, false);
    }
}

function openCloudUpload(node) {
    cloudUploadNode = node;
    $("cloud-upload-form").reset();
    $("cloud-file").disabled = node !== null;
    $("cloud-file").required = node === null;
    $("cloud-file-field").hidden = node !== null;
    const preview = $("cloud-upload-preview");
    preview.replaceChildren();
    preview.hidden = node === null;
    if (node !== null) {
        const image = picture(node);
        image.alt = "待分享的项目图片";
        preview.append(image);
        $("cloud-name").value = "参考图 #" + node;
    }
    showCloudUploadStatus("");
    cloudUploadDialog.showModal();
}

async function openCloudShare(node) {
    if (!cloudStatus.user) {
        await openCloudGallery();
        if (!cloudStatus.user) {
            return;
        }
    }
    openCloudUpload(node);
}

function showCloudUploadStatus(message) {
    const status = $("cloud-upload-status");
    status.textContent = message;
    status.hidden = !message;
}

async function publishCloudImage(event) {
    event.preventDefault();
    const name = $("cloud-name").value.trim();
    const tags = readTags($("cloud-tags").value);
    const file = $("cloud-file").files[0];
    if (!name) {
        showCloudUploadStatus("请填写图片名称。");
        return;
    }
    if (tags.length > 20 || tags.some((tag) => tag.length > 40)) {
        showCloudUploadStatus("最多 20 个标签，每个标签不超过 40 个字符。");
        return;
    }
    if (cloudUploadNode === null && (!file || (file.type && !["image/png", "image/jpeg"].includes(file.type)))) {
        showCloudUploadStatus("请选择 PNG 或 JPEG 图片。");
        return;
    }
    if (file && file.size > cloudUploadLimit) {
        showCloudUploadStatus("图片不能超过 20 MB。");
        return;
    }

    const controls = event.currentTarget.querySelectorAll("button");
    for (const control of controls) {
        control.disabled = true;
    }
    $("cloud-publish").setAttribute("aria-busy", "true");
    showCloudUploadStatus("正在上传图片…");
    try {
        if (cloudUploadNode === null) {
            const params = new URLSearchParams({ name });
            for (const tag of tags) {
                params.append("tag", tag);
            }
            await api("/cloud/gallery/upload?" + params, "POST", file);
        } else {
            await api("/cloud/nodes/" + cloudUploadNode + "/share", "POST", { name, tags });
        }
        cloudUploadDialog.close();
        toast("图片已提交，审核通过后公开。");
        if (cloudDialog.open) {
            await loadCloudGallery();
        }
    } catch (error) {
        showCloudUploadStatus(error.message);
    } finally {
        $("cloud-publish").removeAttribute("aria-busy");
        for (const control of controls) {
            control.disabled = false;
        }
    }
}

$("cloud-button").onclick = openCloudGallery;
cloudAccountButton.onclick = openCloudAccount;
for (const button of cloudLoginButtons) {
    button.onclick = signInToCloud;
}
for (const button of cloudLogoutButtons) {
    button.onclick = signOutOfCloud;
}
$("cloud-upload").onclick = () => {
    openCloudUpload(null);
};
$("cloud-search-form").onsubmit = (event) => {
    event.preventDefault();
    void loadCloudGallery();
};
$("cloud-file").onchange = (event) => {
    const file = event.currentTarget.files[0];
    const field = $("cloud-name");
    if (file && !field.value.trim()) {
        field.value = file.name.replace(/\.[^.]+$/, "").slice(0, 100) || "未命名参考图";
    }
};
$("cloud-upload-form").onsubmit = publishCloudImage;
cloudUploadDialog.addEventListener("cancel", (event) => {
    if ($("cloud-publish").disabled) {
        event.preventDefault();
    }
});

void refreshCloudStatus().catch(() => {
    // 打开云端图库时会重新读取账号状态。
});

let reviewRequest = 0;
async function loadReview(page = 1, action = {}) {
    const request = ++reviewRequest;
    const tab = $("review-tab").value;
    const search = $("review-search").value.trim() || undefined;
    const list = $("review-items");
    const summary = $("review-summary");
    list.replaceChildren();
    $("review-pages").replaceChildren();
    summary.textContent = "正在查询…";
    try {
        const result = await api("/cloud/admin", "POST", {tab, search, page: String(page), ...action});
        if (request !== reviewRequest || !cloudStatus.user?.admin) return;
        page = Math.min(page, result.pages);
        summary.textContent = "待审账号 " + result.users + "　待审素材 " + result.images +
            "　累计审核通过率 " + result.rate + "%　查询结果 " + result.count + " 条";
        const events = {registration:"注册申请", login:"登录", upload:"提交素材", user_approved:"注册通过",
            user_rejected:"注册驳回", image_approved:"素材通过", image_rejected:"素材驳回"};
        for (const item of result.items) {
            const row = element("div", undefined, "review-bar review-row");
            if (tab === "image") {
                const preview = element("a");
                preview.href = "/api/cloud/gallery/" + item.id + "/image";
                preview.target = "_blank";
                preview.rel = "noopener";
                const thumb = element("img");
                thumb.src = "/api/cloud/gallery/" + item.id + "/thumbnail";
                thumb.alt = "打开原图";
                preview.append(thumb);
                row.append(preview);
            }
            const text = tab === "log" ? item.label.replace(/ · (\w+) #/, (_, key) => " · " + (events[key] || key) + " #") : item.label;
            const label = element("div", text);
            label.append(element("small", item.time + " UTC"));
            row.append(label);
            if (tab !== "log") {
                const decide = decision => loadReview(page, {decision, id: String(item.id)});
                row.append(button("通过", () => decide("approved")), button("驳回", () => decide("rejected"), "ghost"));
            }
            list.append(row);
        }
        if (!result.items.length) list.append(element("p", "暂无记录"));
        renderPager($("review-pages"), page, result.pages, next => loadReview(next));
    } catch (error) {
        if (request === reviewRequest) summary.textContent = error.message;
    }
}
$("open-admin").onclick = () => {
    $("admin-panel").showModal();
    loadReview();
};
$("review-tab").onchange = () => {
    $("review-search").value = "";
    loadReview();
};
$("review-filter").onsubmit = event => {
    event.preventDefault();
    loadReview();
};

const adminLoginDialog = $("admin-login-dialog");
function enterAdmin() {
    if (!cloudStatus.user?.admin) return;
    adminLoginDialog.close();
    $("open-admin").click();
}
$("admin-entry").onclick = async () => {
    adminLoginDialog.showModal();
    $("admin-verify").hidden = $("admin-switch").hidden = true;
    $("admin-login-notice").textContent = "正在确认账号…";
    try {
        await refreshCloudStatus();
        if (adminLoginDialog.open) enterAdmin();
    } catch (error) {
        $("admin-login-notice").textContent = error.message;
    }
};
$("admin-verify").onclick = async () => {
    await signInToCloud();
    if (adminLoginDialog.open) enterAdmin();
};
$("admin-switch").onclick = signOutOfCloud;

const serviceDialog = $("services-dialog");
const serviceLabels = {
    online: "已连接", offline: "连接失败", unconfigured: "未配置", degraded: "云端数据库异常",
    unsupported: "不支持检测", unknown: "无法确认", checking: "检测中…"
};
function showService(key, state) {
    const row = $("service-" + key);
    row.dataset.state = state;
    row.textContent = serviceLabels[state] || serviceLabels.unknown;
}
async function checkServices() {
    const refresh = $("service-refresh");
    if (refresh.disabled) return;
    refresh.disabled = true;
    const message = $("service-message");
    message.textContent = "";
    const keys = ["workbench", "database", "cloud"];
    keys.forEach(key => showService(key, "checking"));
    try {
        const response = await fetch("/api/services", {cache: "no-store", signal: AbortSignal.timeout(9000)});
        if (!response.ok) throw new Error();
        const state = await response.json();
        keys.forEach(key => showService(key, state[key]));
        const hint = state.database !== "online" ? "请检查 MySQL 进程和连接配置，然后重启工作台。"
            : state.cloud === "unconfigured" ? "可使用本机项目。配置账号服务后即可登录和审核。"
            : state.cloud !== "online" ? "请检查账号服务及其数据库，确认服务地址和版本。"
            : "服务连接正常。此检测不发送验证码。";
        message.textContent = hint + "　" + new Date().toLocaleTimeString();
    } catch {
        showService("workbench", "offline");
        showService("database", "unknown");
        showService("cloud", "unknown");
        message.textContent = "未收到工作台响应，请检查服务后重试。";
    } finally {
        refresh.disabled = false;
    }
}
$("service-button").onclick = $("admin-services").onclick = () => {
    serviceDialog.showModal();
    checkServices();
};
$("service-refresh").onclick = checkServices;
