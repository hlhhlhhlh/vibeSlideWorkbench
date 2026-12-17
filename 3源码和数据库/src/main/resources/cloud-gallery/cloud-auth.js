"use strict";

const form = document.querySelector('form[action="/authorize/verify"]');
if (form) {
    const submitButton = form.querySelector('button[type="submit"]');
    form.addEventListener("submit", (event) => {
        if (submitButton.disabled) {
            event.preventDefault();
            return;
        }
        submitButton.disabled = true;
    });
    window.addEventListener("pageshow", () => {
        submitButton.disabled = false;
    });
}
