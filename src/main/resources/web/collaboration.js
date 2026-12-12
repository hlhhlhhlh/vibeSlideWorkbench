"use strict";

const memberDialog = $("members-dialog");
const invitePrefix = "#/invite/";
let invitationUpdate = 0;
let joiningInvitation = false;
let deckToShare = null;

function incomingInvitation() {
    if (location.hash.startsWith(invitePrefix)) {
        return location.hash.slice(invitePrefix.length);
    }
    return null;
}

async function joinInvitation() {
    const token = incomingInvitation();
    if (token === null || joiningInvitation) {
        return;
    }
    joiningInvitation = true;
    try {
        await refreshCloudStatus();
        if (incomingInvitation() !== token) {
            return;
        }
        if (!cloudStatus.user) {
            await openCloudAccount();
        }
        if (!cloudStatus.user || incomingInvitation() !== token) {
            return;
        }
        const result = await api("/invitations/accept", "POST", { token });
        if (incomingInvitation() === token) {
            if (cloudAccountDialog.open) {
                cloudAccountDialog.close();
            }
            location.hash = "#/deck/" + result.deck;
        }
    } catch (error) {
        if (error.status === 401) {
            await openCloudAccount();
        } else if (error.status === 404 && incomingInvitation() === token) {
            location.hash = "#/";
        }
        toast(error.message, "error");
    } finally {
        joiningInvitation = false;
    }
}

async function readMembers(deck) {
    const { members } = await api("/decks/" + deck + "/members");
    if (Number(memberDialog.dataset.deck) !== deck) {
        return;
    }
    const list = $("members-list");
    list.replaceChildren();
    if (!members.length) {
        list.append(element("p", "尚未共享给其他账号。", "muted"));
    }
    for (const member of members) {
        let permission = "仅查看";
        if (member.permission === "editor") {
            permission = "可编辑";
        }
        const row = element("div", undefined, "member-row");
        row.append(element("strong", member.email), element("span", permission, "muted"),
            button("移除", () => changeMember(deck, member.email, "remove"), "ghost small"));
        list.append(row);
    }
}

async function changeMember(deck, email, permission) {
    try {
        await api("/decks/" + deck + "/members", "POST", { email, permission });
        await Promise.all([readMembers(deck), readInvitation(deck)]);
        $("member-email").value = "";
    } catch (error) {
        toast(error.message, "error");
    }
}

async function showMembers(deck) {
    await refreshCloudStatus();
    if (state.deck !== deck) {
        return;
    }
    if (!cloudStatus.user) {
        deckToShare = deck;
        await openCloudAccount();
        return;
    }
    memberDialog.dataset.deck = String(deck);
    $("members-form").hidden = state.data?.deck.owner_id == null;
    $("members-list").replaceChildren(element("p", "正在加载成员…", "muted"));
    renderInvitation({ active: false });
    if (!memberDialog.open) {
        memberDialog.showModal();
    }
    await Promise.all([readMembers(deck), readInvitation(deck)]);
}

$("members-button").onclick = () => {
    if (state.deck !== null) {
        void showMembers(state.deck).catch(showError);
    }
};

$("members-form").onsubmit = async (event) => {
    event.preventDefault();
    const control = event.submitter;
    setPending(control, true);
    try {
        await changeMember(Number(memberDialog.dataset.deck), $("member-email").value.trim(), $("member-permission").value);
    } finally {
        setPending(control, false);
    }
};

function renderInvitation(info) {
    $("invite-revoke").hidden = !info.active;
    $("invite-link-group").hidden = !info.url;
    $("invite-url").value = info.url ?? "";
    $("invite-url").dataset.linkId = info.link_id ?? "";
    $("invite-generate").disabled = !cloudStatus.lan_login_available;
    let label = "生成邀请链接";
    let notice = "同一局域网的队友可用邮箱验证码登录并加入项目。";
    if (!cloudStatus.lan_login_available) {
        notice = "生成邀请链接需要配置队友可以访问的云服务。";
    }
    if (info.active) {
        label = "生成新邀请链接";
        notice = "当前链接有效至 " + new Date(info.expires_at * 1000).toLocaleString("zh-CN");
    }
    $("invite-generate").textContent = label;
    $("invite-status").textContent = notice;
}

async function readInvitation(deck) {
    const update = ++invitationUpdate;
    const info = await api("/decks/" + deck + "/invitation");
    if (update === invitationUpdate && Number(memberDialog.dataset.deck) === deck) {
        const field = $("invite-url");
        if (info.active && field.dataset.linkId === info.link_id) {
            info.url = field.value;
        }
        renderInvitation(info);
    }
}

$("invite-form").onsubmit = async (event) => {
    event.preventDefault();
    const deck = Number(memberDialog.dataset.deck);
    const update = ++invitationUpdate;
    const button = $("invite-generate");
    setPending(button, true);
    $("invite-status").textContent = "正在开启局域网共享…";
    try {
        const info = await api("/decks/" + deck + "/invitation", "POST", { permission: $("invite-permission").value });
        if (update === invitationUpdate && Number(memberDialog.dataset.deck) === deck) {
            renderInvitation({ ...info, active: true });
            $("members-form").hidden = false;
            $("invite-url").select();
            void refresh(true).catch(showError);
        }
    } catch (error) {
        if (update === invitationUpdate) {
            $("invite-status").textContent = error.message;
        }
    } finally {
        setPending(button, false);
        button.disabled = !cloudStatus.lan_login_available;
    }
};

$("invite-copy").onclick = async () => {
    const field = $("invite-url");
    field.select();
    try {
        if (navigator.clipboard) {
            await navigator.clipboard.writeText(field.value);
        } else if (!document.execCommand("copy")) {
            throw new Error();
        }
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
        if (update === invitationUpdate) {
            renderInvitation({ active: false });
        }
    } catch (error) {
        toast(error.message, "error");
    }
};

document.addEventListener("slidebranch-login-required", () => {
    if (!cloudAccountDialog.open) {
        void openCloudAccount();
    }
});

document.addEventListener("slidebranch-cloud-session", () => {
    if (cloudStatus.user && incomingInvitation() !== null) {
        void joinInvitation();
        return;
    }
    if (cloudStatus.user && deckToShare !== null) {
        const deck = deckToShare;
        deckToShare = null;
        if (state.deck === deck) {
            if (cloudAccountDialog.open) {
                cloudAccountDialog.close();
            }
            void showMembers(deck).catch(showError);
        }
        return;
    }
    if (!cloudStatus.user && (!cloudStatus.local || state.data?.deck.owner_id != null)) {
        if (memberDialog.open) {
            memberDialog.close();
        }
        history.replaceState(null, "", "#/");
        route();
        return;
    }
    if (state.deck === null) {
        void loadHome().catch(showError);
    }
});

window.addEventListener("hashchange", () => {
    void joinInvitation();
});
void joinInvitation();
