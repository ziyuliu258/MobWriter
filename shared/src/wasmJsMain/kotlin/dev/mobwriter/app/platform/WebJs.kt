@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.mobwriter.app.platform

import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny

/**
 * IndexedDB 的一个 `kv` 表。`key` 存不可导出的 AES-GCM 密钥；`s:` 开头的值是 `{iv, data}` 密文，
 * 其余是 Base64 文本。读一遍全部交给 Kotlin，之后的写入按顺序排在一条队列上。
 */
internal fun jsLoadStore(
    emit: (String, String) -> Unit,
    broken: (String) -> Unit,
    done: (Boolean) -> Unit,
    fail: (String) -> Unit,
): Unit = js(
    """{
    const store = {};
    globalThis.__mobwriter = store;
    const toBase64 = (bytes) => {
        let text = '';
        for (let i = 0; i < bytes.length; i += 32768) text += String.fromCharCode.apply(null, bytes.subarray(i, i + 32768));
        return btoa(text);
    };
    const fromBase64 = (text) => {
        const raw = atob(text);
        const bytes = new Uint8Array(raw.length);
        for (let i = 0; i < raw.length; i++) bytes[i] = raw.charCodeAt(i);
        return bytes;
    };
    store.toBase64 = toBase64;
    store.fromBase64 = fromBase64;
    const run = (mode, action) => new Promise((resolve, reject) => {
        const transaction = store.db.transaction('kv', mode);
        const request = action(transaction.objectStore('kv'));
        transaction.oncomplete = () => resolve(request.result);
        transaction.onerror = () => reject(transaction.error);
        transaction.onabort = () => reject(transaction.error);
    });
    store.run = run;
    store.queue = Promise.resolve();
    (async () => {
        store.db = await new Promise((resolve, reject) => {
            const request = indexedDB.open('mobwriter', 1);
            request.onupgradeneeded = () => request.result.createObjectStore('kv');
            request.onsuccess = () => resolve(request.result);
            request.onerror = () => reject(request.error);
        });
        const secure = !!(globalThis.crypto && globalThis.crypto.subtle);
        if (secure) {
            let key = await run('readonly', (s) => s.get('key'));
            if (!key) {
                const made = await crypto.subtle.generateKey({ name: 'AES-GCM', length: 256 }, false, ['encrypt', 'decrypt']);
                try { await run('readwrite', (s) => s.add(made, 'key')); } catch (error) {}
                key = await run('readonly', (s) => s.get('key'));
            }
            store.key = key;
        }
        const names = await run('readonly', (s) => s.getAllKeys());
        for (const name of names) {
            if (name === 'key') continue;
            const value = await run('readonly', (s) => s.get(name));
            if (name.startsWith('s:')) {
                try {
                    const plain = await crypto.subtle.decrypt({ name: 'AES-GCM', iv: value.iv }, store.key, value.data);
                    emit(name, toBase64(new Uint8Array(plain)));
                } catch (error) {
                    broken(name);
                }
            } else {
                emit(name, value);
            }
        }
        done(secure);
    })().catch((error) => fail(String(error)));
}""",
)

internal fun jsPut(name: String, data: String, secret: Boolean, failed: () -> Unit): Unit = js(
    """{
    const store = globalThis.__mobwriter;
    store.queue = store.queue.then(async () => {
        let value = data;
        if (secret) {
            const iv = crypto.getRandomValues(new Uint8Array(12));
            const sealed = await crypto.subtle.encrypt({ name: 'AES-GCM', iv: iv }, store.key, store.fromBase64(data));
            value = { iv: iv, data: sealed };
        }
        await store.run('readwrite', (s) => s.put(value, name));
    }).catch(() => failed());
}""",
)

internal fun jsRemove(name: String, failed: () -> Unit): Unit = js(
    """{
    const store = globalThis.__mobwriter;
    store.queue = store.queue.then(() => store.run('readwrite', (s) => s.delete(name))).catch(() => failed());
}""",
)

internal fun jsPickFile(accept: String, picked: (JsAny, String, Double) -> Unit): Unit = js(
    """{
    const input = document.createElement('input');
    input.type = 'file';
    input.accept = accept;
    input.style.display = 'none';
    input.onchange = () => {
        const file = input.files && input.files[0];
        input.remove();
        if (file) picked(file, file.name, file.size);
    };
    input.oncancel = () => input.remove();
    document.body.appendChild(input);
    input.click();
}""",
)

internal fun jsReadFile(file: JsAny, done: (String) -> Unit, failed: () -> Unit): Unit = js(
    """{
    file.arrayBuffer().then(
        (buffer) => done(globalThis.__mobwriter.toBase64(new Uint8Array(buffer))),
        () => failed());
}""",
)

internal fun jsDownload(name: String, mime: String, data: String): Unit = js(
    """{
    const blob = new Blob([globalThis.__mobwriter.fromBase64(data)], { type: mime });
    const url = URL.createObjectURL(blob);
    const link = document.createElement('a');
    link.href = url;
    link.download = name;
    document.body.appendChild(link);
    link.click();
    link.remove();
    setTimeout(() => URL.revokeObjectURL(url), 60000);
}""",
)

internal fun jsOpenWindow(url: String): Unit = js("{ window.open(url, '_blank', 'noopener,noreferrer'); }")
