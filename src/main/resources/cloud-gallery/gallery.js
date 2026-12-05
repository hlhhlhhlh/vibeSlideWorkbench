"use strict";

const form = document.getElementById("search");
const query = document.getElementById("query");
const gallery = document.getElementById("gallery");
const statusLine = document.getElementById("status");
const more = document.getElementById("more");
let lastQuery = "";
let nextBefore = null;
let activeRequest;

function renderItem(item) {
    const card = document.createElement("article");
    card.className = "card";

    const link = document.createElement("a");
    link.href = "/api/gallery/" + item.id + "/image";

    const image = document.createElement("img");
    image.src = "/api/gallery/" + item.id + "/thumbnail";
    image.alt = "";
    image.loading = "lazy";
    image.decoding = "async";

    const title = document.createElement("h2");
    title.className = "card-title";
    title.textContent = item.name;
    link.append(image, title);
    card.append(link);

    if (item.tags.length > 0) {
        const tags = document.createElement("p");
        tags.className = "card-tags";
        tags.textContent = item.tags.join(" · ");
        card.append(tags);
    }
    return card;
}

async function load(reset) {
    activeRequest?.abort();
    const request = new AbortController();
    activeRequest = request;

    if (reset) {
        lastQuery = query.value.trim();
        nextBefore = null;
        gallery.replaceChildren();
    }
    const params = new URLSearchParams({ q: lastQuery });
    if (nextBefore !== null) {
        params.set("before", nextBefore);
    }

    statusLine.textContent = "正在加载…";
    more.disabled = true;
    try {
        const response = await fetch("/api/gallery?" + params, { signal: request.signal });
        if (!response.ok) {
            throw new Error("图库暂时无法加载，请重试。");
        }
        const result = await response.json();
        if (activeRequest !== request) {
            return;
        }
        gallery.append(...result.items.map(renderItem));
        nextBefore = result.next_before ?? null;
        statusLine.textContent = "";
        if (gallery.childElementCount === 0) {
            if (lastQuery) {
                statusLine.textContent = "没有找到符合条件的图片。";
            } else {
                statusLine.textContent = "还没有共享图片。";
            }
        }
    } catch (error) {
        if (activeRequest === request) {
            statusLine.textContent = "图库暂时无法加载，请重试。";
        }
    } finally {
        if (activeRequest === request) {
            more.hidden = nextBefore === null;
            more.disabled = false;
        }
    }
}

form.addEventListener("submit", (event) => {
    event.preventDefault();
    void load(true);
});

more.addEventListener("click", () => {
    void load(false);
});

void load(true);
