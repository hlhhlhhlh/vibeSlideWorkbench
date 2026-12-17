"use strict";

const trashCandidateDialog = $("trash-candidate-dialog");
const trashCandidateStatus = $("trash-candidate-status");
const trashTargetProject = $("trash-target-project");
const trashTargetSlide = $("trash-target-slide");
const trashCandidateSubmit = $("trash-candidate-submit");
let candidateRestore;
let destinationPages = [];

function trashCandidateRestoreButton(candidate) {
    return button("恢复到…", () => openCandidateRestore(candidate), "ghost", false, "restore");
}

function trashCandidateActions(candidate) {
    const remove = button("永久删除", () => deleteTrashCandidate(candidate, remove), "ghost danger");
    return [trashCandidateRestoreButton(candidate), remove];
}

async function openCandidateRestore(candidate) {
    const request = { ...candidate };
    candidateRestore = request;
    destinationPages = [];
    $("trash-candidate-title").textContent = "恢复" + candidate.title;
    trashCandidateStatus.textContent = "正在加载可编辑的项目…";
    trashTargetProject.replaceChildren(destinationOption("选择项目"));
    renderDestinationSlides();
    trashCandidateDialog.showModal();
    try {
        const { pages } = await api("/trash/destinations");
        if (candidateRestore !== request || !trashCandidateDialog.open) return;
        destinationPages = pages;
        const projects = new Map(pages.map((page) => [page.deck_id, page.project_title]));
        for (const [id, title] of projects) trashTargetProject.append(destinationOption(title, id));
        const original = pages.find((page) => page.id === request.originalSlide);
        if (original) trashTargetProject.value = String(original.deck_id);
        renderDestinationSlides(original?.id);
        trashCandidateStatus.textContent = projects.size ? "" : "请先创建或恢复一个可编辑的页面。";
    } catch (error) {
        if (candidateRestore === request && trashCandidateDialog.open) trashCandidateStatus.textContent = error.message;
    }
}

function destinationOption(title, id = "") {
    const option = element("option", title);
    option.value = String(id);
    return option;
}

function renderDestinationSlides(original) {
    const pages = destinationPages.filter((page) => String(page.deck_id) === trashTargetProject.value);
    trashTargetProject.disabled = destinationPages.length === 0;
    trashTargetSlide.replaceChildren(destinationOption("选择页面"), ...pages.map((page) => destinationOption(page.title, page.id)));
    trashTargetSlide.disabled = pages.length === 0;
    trashTargetSlide.value = original ? String(original) : "";
    trashCandidateSubmit.disabled = trashUpdating || !trashTargetSlide.value;
}

function trashCandidateSource(candidate) {
    return { kind: candidate.root.kind, id: candidate.root.id, node: candidate.node };
}

async function deleteTrashCandidate(candidate, control) {
    if (trashUpdating) {
        return;
    }
    const message = "「" + candidate.title + "」将被永久删除，此操作无法撤销。";
    if (!await confirmAction("永久删除候选图？", message, "永久删除")) {
        return;
    }
    void updateTrash(control, "/trash/candidate/delete", trashCandidateSource(candidate), async () => {
        await candidate.onChange?.();
        toast("已永久删除" + candidate.title);
    });
}

trashTargetProject.onchange = () => renderDestinationSlides();
trashTargetSlide.onchange = () => { trashCandidateSubmit.disabled = trashUpdating || !trashTargetSlide.value; };
$("trash-candidate-form").onsubmit = (event) => {
    event.preventDefault();
    const request = candidateRestore;
    const slide = Number(trashTargetSlide.value);
    if (!request || !slide) return;
    const location = trashTargetProject.selectedOptions[0].textContent + " / " + trashTargetSlide.selectedOptions[0].textContent;
    void updateTrash(trashCandidateSubmit, "/trash/candidate/restore-to", { ...trashCandidateSource(request), slide }, async () => {
        if (candidateRestore === request && trashCandidateDialog.open) trashCandidateDialog.close();
        await request.onChange?.();
        toast("已恢复到「" + location + "」");
    });
};
