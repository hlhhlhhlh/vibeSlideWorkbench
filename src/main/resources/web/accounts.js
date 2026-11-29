"use strict";

const accountDialog = $("account-dialog");
const accountPassword = $("account-password");
const passwordHelp = $("account-password-help");
const memberDialog = $("members-dialog");
const invitePrefix = "#/invite/";
let minimumPasswordLength;
let invitationUpdate = 0;

function incomingInvitation() {
    return location.hash.startsWith(invitePrefix) ? location.hash.slice(invitePrefix.length) : null;
}

async function refreshAccount() {
    const account = await api("/account");
    const { user, enabled } = account;
    minimumPasswordLength = account.minimumPasswordLength;
    renderPasswordHelp();
    const required = enabled && !user;
    $("account-form").hidden = !!user;
    $("account-logout").hidden = !user;
    $("account-button").textContent = required ? "登录" : "账号";
    $("settings-button").hidden = enabled && !user?.workspaceAdmin;
    $("home-settings").hidden = enabled && !user?.workspaceAdmin;
    document.body.dataset.accountRequired = String(required);
    $("account-status").textContent = user ? "当前账号：" + user.username
        : enabled ? (incomingInvitation() !== null ? "登录或注册后即可加入受邀项目。" : "登录已有账号，或注册一个新账号。")
        : "首个注册账号将启用多用户功能，并成为现有本地项目的所有者。";
    return required;
}

function promptForAccount() {
    if (!accountDialog.open) accountDialog.showModal();
}

$("account-button").onclick = () => {
    promptForAccount();
    void refreshAccount().catch((error) => toast(error.message));
};

document.addEventListener("slidebranch-login-required", () => {
    document.body.dataset.accountRequired = "true";
    $("deck-grid").replaceChildren();
    $("deck-count").textContent = "";
    if (state.data) {
        state.request++;
        state.data = null;
        state.serialized = "";
        render();
    }
    promptForAccount();
    void refreshAccount().catch((error) => toast(error.message));
});

function reloadAccountView(destination = "#/") {
    history.replaceState(null, "", destination);
    window.location.reload();
}

async function acceptInvitation(token) {
    try {
        if (!token) throw new Error("邀请链接不完整。");
        const result = await api("/account/accept-invitation", "POST", { token });
        reloadAccountView("#/deck/" + result.deck);
    } catch (error) {
        history.replaceState(null, "", "#/");
        if (await refreshAccount()) promptForAccount();
        else if (accountDialog.open) accountDialog.close();
        route();
        toast(error.message);
    }
}

function renderPasswordHelp() {
    if (!minimumPasswordLength) return;
    const length = Array.from(accountPassword.value).length;
    let message = "注册密码至少 " + minimumPasswordLength + " 个字符";
    if (length >= minimumPasswordLength) {
        message = "密码长度符合注册要求";
    } else if (length > 0) {
        message = "注册密码还差 " + (minimumPasswordLength - length) + " 个字符";
    }
    passwordHelp.textContent = message + "，请避开用户名、常见密码和简单重复。";
}

accountPassword.addEventListener("input", renderPasswordHelp);

$("account-form").onsubmit = async (event) => {
    event.preventDefault();
    const form = event.currentTarget;
    const action = event.submitter?.value === "register" ? "register" : "login";
    const username = $("account-name").value.trim();
    const password = accountPassword.value;
    if (!username) {
        $("account-status").textContent = "请填写用户名。";
        return;
    }
    const buttons = form.querySelectorAll("button");
    buttons.forEach((button) => { button.disabled = true; });
    try {
        await api("/account/" + action, "POST", { username, password });
        const token = incomingInvitation();
        if (token === null) reloadAccountView();
        else await acceptInvitation(token);
    } catch (error) {
        $("account-status").textContent = error.message;
    } finally {
        buttons.forEach((button) => { button.disabled = false; });
    }
};

$("account-logout").onclick = async () => {
    try {
        await api("/account/logout", "POST", {});
        reloadAccountView();
    } catch (error) {
        toast(error.message);
    }
};

async function readMembers(deck) {
    const { members } = await api("/decks/" + deck + "/members");
    if (Number(memberDialog.dataset.deck) !== deck) return;
    const list = $("members-list");
    list.replaceChildren();
    if (!members.length) list.append(element("p", "尚未共享给其他账号。", "muted"));
    for (const member of members) {
        const row = element("div", undefined, "member-row");
        row.append(element("strong", member.username),
            element("span", member.permission === "editor" ? "可编辑" : "仅查看", "muted"),
            button("移除", () => changeMember(deck, member.username, "remove"), "ghost small"));
        list.append(row);
    }
}

async function changeMember(deck, username, permission) {
    try {
        await api("/decks/" + deck + "/members", "POST", { username, permission });
        await Promise.all([readMembers(deck), readInvitation(deck)]);
        $("member-name").value = "";
    } catch (error) {
        toast(error.message);
    }
}

$("members-button").onclick = () => {
    if (state.deck === null) return;
    memberDialog.dataset.deck = String(state.deck);
    $("members-list").replaceChildren(element("p", "正在加载成员…", "muted"));
    renderInvitation({ active: false });
    memberDialog.showModal();
    void Promise.all([readMembers(state.deck), readInvitation(state.deck)]).catch((error) => toast(error.message));
};

$("members-form").onsubmit = (event) => {
    event.preventDefault();
    void changeMember(Number(memberDialog.dataset.deck), $("member-name").value.trim(), $("member-permission").value);
};

function renderInvitation(info) {
    $("invite-revoke").hidden = !info.active;
    $("invite-generate").textContent = info.active ? "生成新邀请链接" : "生成邀请链接";
    $("invite-link-group").hidden = !info.url;
    $("invite-url").value = info.url ?? "";
    $("invite-url").dataset.linkId = info.link_id ?? "";
    $("invite-status").textContent = info.active
        ? "当前链接有效至 " + new Date(info.expires_at * 1000).toLocaleString("zh-CN")
        : "链接生成后，队友可在同一局域网登录并加入项目。";
}

async function readInvitation(deck) {
    const update = ++invitationUpdate;
    const info = await api("/decks/" + deck + "/invitation");
    if (update === invitationUpdate && Number(memberDialog.dataset.deck) === deck) {
        const field = $("invite-url");
        if (info.active && field.dataset.linkId === info.link_id) info.url = field.value;
        renderInvitation(info);
    }
}

$("invite-form").onsubmit = async (event) => {
    event.preventDefault();
    const deck = Number(memberDialog.dataset.deck);
    const update = ++invitationUpdate;
    const button = $("invite-generate");
    button.disabled = true;
    $("invite-status").textContent = "正在开启局域网共享…";
    try {
        const info = await api("/decks/" + deck + "/invitation", "POST", { permission: $("invite-permission").value });
        if (update !== invitationUpdate || Number(memberDialog.dataset.deck) !== deck) return;
        renderInvitation({ ...info, active: true });
        $("invite-url").select();
    } catch (error) {
        if (update === invitationUpdate) $("invite-status").textContent = error.message;
    } finally {
        button.disabled = false;
    }
};

$("invite-copy").onclick = async () => {
    const field = $("invite-url");
    field.select();
    try {
        if (navigator.clipboard) await navigator.clipboard.writeText(field.value);
        else if (!document.execCommand("copy")) throw new Error();
        toast("邀请链接已复制。");
    } catch {
        $("invite-status").textContent = "已选中邀请链接，可按 Ctrl+C 复制。";
    }
};

$("invite-revoke").onclick = async () => {
    const deck = Number(memberDialog.dataset.deck);
    const update = ++invitationUpdate;
    try {
        await api("/decks/" + deck + "/invitation", "DELETE");
        if (update === invitationUpdate) renderInvitation({ active: false });
    } catch (error) {
        toast(error.message);
    }
};

void refreshAccount().then((requiresLogin) => {
    if (requiresLogin) {
        promptForAccount();
    } else if (incomingInvitation() !== null) {
        return acceptInvitation(incomingInvitation());
    }
}).catch((error) => toast(error.message));
