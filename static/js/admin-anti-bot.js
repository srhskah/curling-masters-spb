/**
 * 已登录用户写接口反自动化：自动附带签名/人机验证头，处理二次密码与限流提示。
 * 超管页面也会加载；服务端对超管旁路，对普管与普通用户均强制守卫。
 */
(function () {
    'use strict';

    const META = {
        enabled: () => (document.querySelector('meta[name="anti-bot-enabled"]') || {}).content === 'true',
        siteKey: () => (document.querySelector('meta[name="anti-bot-recaptcha-site-key"]') || {}).content || '',
        v2SiteKey: () => (document.querySelector('meta[name="anti-bot-recaptcha-v2-site-key"]') || {}).content || ''
    };

    // 与 AntiBotProperties.protectedPathPatterns 对齐（前缀/精确）
    const PROTECTED_PREFIXES = [
        '/user/batch-add',
        '/user/edit/',
        '/user/delete/',
        '/user/reset-password',
        '/user/change-password',
        '/user/profile/update',
        '/user/registration-ban/',
        '/ops/console/',
        '/ops/system-config/',
        '/admin/console/',
        '/admin/system-config/',
        '/series/save',
        '/series/delete/',
        '/season/save',
        '/season/delete/',
        '/tournamentLevel/save',
        '/tournamentLevel/delete/',
        '/notification/save',
        '/notification/delete/',
        '/notification/pin/',
        '/notification/reset-password/',
        '/notification/mark-unread/',
        '/notification/mark-all-read',
        '/notification/api/',
        '/tournament/save',
        '/tournament/delete/',
        '/tournament/ranking/',
        '/tournament/ranking-priority/',
        '/tournament/group-ranking/',
        '/tournament/batch-set-sets/',
        '/tournament/competition/',
        '/tournament/registration/',
        '/match/save',
        '/match/score/save/'
    ];

    const EXACT_PROTECTED = new Set([
        '/user/batch-add',
        '/user/reset-password',
        '/user/change-password',
        '/user/profile/update',
        '/series/save',
        '/season/save',
        '/tournamentLevel/save',
        '/notification/save',
        '/notification/mark-all-read',
        '/tournament/save',
        '/match/save'
    ]);

    /** /tournament/{id}/draw/** 、 /tournament/{id}/knockout-draw/** */
    function isTournamentDrawPath(pathname) {
        return /^\/tournament\/[^/]+\/(draw|knockout-draw)(\/|$)/.test(pathname || '');
    }

    let captchaPass = '';
    let pendingActionPassword = '';
    let originalFetch = null;
    let recaptchaV3Ready = null;

    function pathOnly(url) {
        try {
            const u = new URL(url, window.location.origin);
            return u.pathname;
        } catch (_) {
            return String(url || '').split('?')[0];
        }
    }

    function isProtectedPath(pathname) {
        if (!pathname) return false;
        if (EXACT_PROTECTED.has(pathname)) return true;
        if (isTournamentDrawPath(pathname)) return true;
        return PROTECTED_PREFIXES.some((p) => {
            if (p.endsWith('/')) return pathname.startsWith(p) || pathname === p.slice(0, -1);
            return pathname === p || pathname.startsWith(p + '/');
        });
    }

    function isWriteMethod(method) {
        const m = (method || 'GET').toUpperCase();
        return m === 'POST' || m === 'PUT' || m === 'DELETE' || m === 'PATCH';
    }

    async function sha256Hex(buffer) {
        const digest = await crypto.subtle.digest('SHA-256', buffer);
        return Array.from(new Uint8Array(digest)).map((b) => b.toString(16).padStart(2, '0')).join('');
    }

    async function hmacSha256Hex(keyStr, messageStr) {
        const enc = new TextEncoder();
        const key = await crypto.subtle.importKey(
            'raw',
            enc.encode(keyStr),
            { name: 'HMAC', hash: 'SHA-256' },
            false,
            ['sign']
        );
        const sig = await crypto.subtle.sign('HMAC', key, enc.encode(messageStr));
        return Array.from(new Uint8Array(sig)).map((b) => b.toString(16).padStart(2, '0')).join('');
    }

    async function fetchChallenge() {
        const res = await originalFetch.call(window, '/ops/anti-bot/challenge', {
            method: 'GET',
            credentials: 'same-origin',
            headers: { 'Accept': 'application/json' }
        });
        if (!res.ok) throw new Error('获取 anti-bot challenge 失败');
        return await res.json();
    }

    function ensureRecaptchaV3(siteKey) {
        if (!siteKey) return Promise.resolve(null);
        if (recaptchaV3Ready) return recaptchaV3Ready;
        recaptchaV3Ready = new Promise((resolve, reject) => {
            if (window.grecaptcha && window.grecaptcha.execute) {
                window.grecaptcha.ready(() => resolve(window.grecaptcha));
                return;
            }
            const s = document.createElement('script');
            s.src = 'https://www.google.com/recaptcha/api.js?render=' + encodeURIComponent(siteKey);
            s.async = true;
            s.onload = () => {
                if (!window.grecaptcha) {
                    reject(new Error('reCAPTCHA 加载失败'));
                    return;
                }
                window.grecaptcha.ready(() => resolve(window.grecaptcha));
            };
            s.onerror = () => reject(new Error('reCAPTCHA 脚本加载失败'));
            document.head.appendChild(s);
        });
        return recaptchaV3Ready;
    }

    async function getRecaptchaV3Token(action) {
        const siteKey = META.siteKey();
        if (!siteKey) return '';
        try {
            const g = await ensureRecaptchaV3(siteKey);
            if (!g) return '';
            return await g.execute(siteKey, { action: action || 'admin_write' });
        } catch (_) {
            return '';
        }
    }

    /**
     * 用原生 <dialog showModal()> 进入浏览器 top layer，
     * 避开 Bootstrap modal 的焦点陷阱（否则在 #batchAddModal 上再叠一层时点不进输入框）。
     */
    function openAntiBotDialog(title, bodyHtml) {
        const existing = document.getElementById('antiBotOverlayRoot');
        if (existing) existing.remove();
        const dlg = document.createElement('dialog');
        dlg.id = 'antiBotOverlayRoot';
        dlg.style.cssText = [
            'border:0', 'padding:0', 'border-radius:12px',
            'width:min(440px, calc(100vw - 32px))',
            'box-shadow:0 12px 40px rgba(0,0,0,.25)',
            'max-width:100%'
        ].join(';');
        // 不用 <form method="dialog">：部分浏览器确认时会先关 dialog 导致读到空密码
        dlg.innerHTML = `
<div style="margin:0;">
  <div style="padding:14px 16px;border-bottom:1px solid #e5e7eb;display:flex;justify-content:space-between;align-items:center;gap:8px;">
    <strong style="font-size:16px;">${title}</strong>
    <button type="button" data-anti-bot-cancel aria-label="关闭"
      style="border:0;background:transparent;font-size:22px;line-height:1;cursor:pointer;padding:0 4px;">×</button>
  </div>
  <div style="padding:16px;">${bodyHtml}</div>
</div>
<style>#antiBotOverlayRoot::backdrop{background:rgba(15,23,42,.45);}</style>`;
        document.body.appendChild(dlg);
        return dlg;
    }

    function promptActionPassword() {
        return new Promise((resolve) => {
            if (typeof HTMLDialogElement === 'undefined' || !HTMLDialogElement.prototype.showModal) {
                const v = window.prompt('高危操作确认：请输入当前登录密码');
                resolve(v === null ? null : v);
                return;
            }
            const dlg = openAntiBotDialog(
                '高危操作确认',
                `<p style="margin:0 0 10px;font-size:13px;color:#6b7280;">请输入当前登录密码以继续（仅经请求头发送，不会写入地址栏）。</p>
                 <label for="antiBotActionPasswordInput" style="display:block;font-size:13px;margin-bottom:4px;">登录密码</label>
                 <input type="password" id="antiBotActionPasswordInput" autocomplete="current-password"
                   placeholder="登录密码"
                   style="width:100%;box-sizing:border-box;padding:8px 10px;border:1px solid #d1d5db;border-radius:8px;font-size:14px;">
                 <p id="antiBotPwdHint" style="display:none;margin:8px 0 0;font-size:12px;color:#b91c1c;">请先输入密码</p>
                 <div style="margin-top:14px;display:flex;gap:8px;justify-content:flex-end;">
                   <button type="button" data-anti-bot-cancel class="btn btn-outline-secondary btn-sm">取消</button>
                   <button type="button" data-anti-bot-ok class="btn btn-primary btn-sm">确认</button>
                 </div>`
            );
            const input = dlg.querySelector('#antiBotActionPasswordInput');
            const hint = dlg.querySelector('#antiBotPwdHint');
            let done = false;
            const finish = (val) => {
                if (done) return;
                done = true;
                try { dlg.close(); } catch (_) { /* ignore */ }
                dlg.remove();
                resolve(val);
            };
            dlg.querySelectorAll('[data-anti-bot-cancel]').forEach((el) => {
                el.addEventListener('click', (e) => {
                    e.preventDefault();
                    finish(null);
                });
            });
            dlg.querySelector('[data-anti-bot-ok]').addEventListener('click', (e) => {
                e.preventDefault();
                const pwd = (input && input.value) ? String(input.value) : '';
                if (!pwd) {
                    if (hint) hint.style.display = 'block';
                    try { input.focus(); } catch (_) { /* ignore */ }
                    return;
                }
                finish(pwd);
            });
            input.addEventListener('keydown', (e) => {
                if (e.key === 'Enter') {
                    e.preventDefault();
                    dlg.querySelector('[data-anti-bot-ok]').click();
                }
            });
            dlg.addEventListener('cancel', (e) => {
                e.preventDefault();
                finish(null);
            });
            try {
                dlg.showModal();
            } catch (_) {
                dlg.remove();
                const v = window.prompt('高危操作确认：请输入当前登录密码');
                resolve(v === null ? null : v);
                return;
            }
            setTimeout(() => {
                try { input.focus(); } catch (_) { /* ignore */ }
            }, 0);
        });
    }

    function promptCaptchaChallenge() {
        return new Promise(async (resolve) => {
            const v2Key = META.v2SiteKey();
            if (typeof HTMLDialogElement === 'undefined' || !HTMLDialogElement.prototype.showModal) {
                resolve(null);
                return;
            }
            const dlg = openAntiBotDialog(
                '人机验证',
                `<p style="margin:0 0 12px;font-size:13px;color:#6b7280;">检测到异常自动化操作，请完成验证后继续。</p>
                 <div id="antiBotRecaptchaV2" style="margin-bottom:8px;"></div>
                 <div id="antiBotCaptchaFallback" style="display:none;">
                   <button type="button" class="btn btn-outline-primary btn-sm" id="antiBotConfirmHuman">我是真人，继续</button>
                 </div>
                 <div style="margin-top:14px;display:flex;justify-content:flex-end;">
                   <button type="submit" value="cancel" class="btn btn-outline-secondary btn-sm">取消</button>
                 </div>`
            );
            const cleanup = (pass) => {
                try { dlg.close(); } catch (_) { /* ignore */ }
                dlg.remove();
                resolve(pass);
            };
            dlg.querySelectorAll('[data-anti-bot-cancel]').forEach((el) => {
                el.addEventListener('click', (e) => {
                    e.preventDefault();
                    cleanup(null);
                });
            });
            dlg.addEventListener('cancel', (e) => {
                e.preventDefault();
                cleanup(null);
            });
            try {
                dlg.showModal();
            } catch (_) {
                cleanup(null);
                return;
            }

            async function verifyToken(token, version) {
                const res = await originalFetch.call(window, '/ops/anti-bot/captcha/verify', {
                    method: 'POST',
                    credentials: 'same-origin',
                    headers: {
                        'Content-Type': 'application/json',
                        'X-XSRF-TOKEN': (document.cookie.match(/(?:^|; )XSRF-TOKEN=([^;]*)/) || [])[1]
                            ? decodeURIComponent(document.cookie.match(/(?:^|; )XSRF-TOKEN=([^;]*)/)[1])
                            : ''
                    },
                    body: JSON.stringify({ token: token || '', version: version || 'v2' })
                });
                const data = await res.json().catch(() => ({}));
                if (data && data.success && data.captchaPass) {
                    cleanup(data.captchaPass);
                } else {
                    alert((data && data.message) || '人机验证失败');
                }
            }

            if (v2Key) {
                const s = document.createElement('script');
                s.src = 'https://www.google.com/recaptcha/api.js?onload=antiBotOnV2Load&render=explicit';
                s.async = true;
                window.antiBotOnV2Load = function () {
                    try {
                        window.grecaptcha.render('antiBotRecaptchaV2', {
                            sitekey: v2Key,
                            callback: (token) => verifyToken(token, 'v2')
                        });
                    } catch (e) {
                        dlg.querySelector('#antiBotCaptchaFallback').style.display = 'block';
                    }
                };
                document.head.appendChild(s);
            } else {
                dlg.querySelector('#antiBotCaptchaFallback').style.display = 'block';
                dlg.querySelector('#antiBotConfirmHuman').addEventListener('click', async () => {
                    const token = await getRecaptchaV3Token('admin_captcha_retry');
                    await verifyToken(token, 'v3');
                });
            }
        });
    }

    async function buildAntiBotHeaders(method, pathname, bodyBytes) {
        const challenge = await fetchChallenge();
        const nonce = challenge.nonce;
        const ts = String(challenge.timestamp);
        const signToken = challenge.signToken;
        const bodySha = await sha256Hex(bodyBytes || new Uint8Array());
        const payload = method.toUpperCase() + '\n' + pathname + '\n' + bodySha + '\n' + nonce + '\n' + ts;
        const signature = await hmacSha256Hex(signToken, payload);
        const headers = {
            'X-Anti-Bot-Nonce': nonce,
            'X-Anti-Bot-Timestamp': ts,
            'X-Anti-Bot-Signature': signature
        };
        const recaptcha = await getRecaptchaV3Token('admin_write');
        if (recaptcha) headers['X-Recaptcha-Token'] = recaptcha;
        if (captchaPass) headers['X-Captcha-Pass'] = captchaPass;
        if (pendingActionPassword) headers['X-Action-Password'] = encodeActionPassword(pendingActionPassword);
        return headers;
    }

    /** UTF-8 → Base64，避免非 ASCII / 特殊字符在 HTTP 头中丢失 */
    function encodeActionPassword(pwd) {
        const bytes = new TextEncoder().encode(String(pwd || ''));
        let bin = '';
        bytes.forEach((b) => { bin += String.fromCharCode(b); });
        return 'b64:' + btoa(bin);
    }

    async function bodyToUint8Array(body) {
        if (body == null) return new Uint8Array();
        if (typeof body === 'string') return new TextEncoder().encode(body);
        if (body instanceof Uint8Array) return body;
        if (body instanceof ArrayBuffer) return new Uint8Array(body);
        if (body instanceof Blob) return new Uint8Array(await body.arrayBuffer());
        if (body instanceof FormData) {
            // FormData 边界不可预测；与服务端 CachedBody 不一致时验签失败。
            // 受保护表单改走 URLSearchParams 序列化（见 wrapForms）。
            return new TextEncoder().encode('');
        }
        if (body instanceof URLSearchParams) {
            return new TextEncoder().encode(body.toString());
        }
        return new TextEncoder().encode(String(body));
    }

    async function parseAntiBotError(res) {
        // 成功/非 JSON 响应（如文件下载）切勿 clone().json()，大文件会拖垮内存且干扰后续读取
        const ct = (res.headers.get('Content-Type') || '').toLowerCase();
        if (res.ok && !ct.includes('json')) {
            return {};
        }
        if (!ct.includes('json') && res.status !== 403 && res.status !== 429) {
            return { message: 'HTTP ' + res.status };
        }
        try {
            const data = await res.clone().json();
            return data || {};
        } catch (_) {
            return { message: 'HTTP ' + res.status };
        }
    }

    function installFetchGuard() {
        if (!META.enabled() || originalFetch) return;
        originalFetch = window.fetch.bind(window);
        window.fetch = async function (input, init) {
            init = init || {};
            const method = (init.method || (typeof input === 'object' && input.method) || 'GET').toUpperCase();
            const url = typeof input === 'string' ? input : (input && input.url) || '';
            const pathname = pathOnly(url);
            if (!isWriteMethod(method) || !isProtectedPath(pathname)) {
                return originalFetch(input, init);
            }

            const headers = new Headers(init.headers || {});
            const rawBody = init.body;
            const bodyBytes = await bodyToUint8Array(rawBody);
            const anti = await buildAntiBotHeaders(method, pathname, bodyBytes);
            Object.keys(anti).forEach((k) => headers.set(k, anti[k]));
            // 浏览器会自动带 Sec-Fetch-*；脚本环境无此头会被拦

            let res = await originalFetch(input, Object.assign({}, init, { headers: headers, credentials: init.credentials || 'same-origin' }));

            let err = await parseAntiBotError(res);
            if (res.status === 403 && (err.code === 'ACTION_PASSWORD_REQUIRED'
                    || err.code === 'ACTION_PASSWORD_MISMATCH')) {
                const pwd = await promptActionPassword();
                if (pwd == null) return res;
                pendingActionPassword = pwd;
                try {
                    const anti2 = await buildAntiBotHeaders(method, pathname, bodyBytes);
                    Object.keys(anti2).forEach((k) => headers.set(k, anti2[k]));
                    headers.set('X-Action-Password', encodeActionPassword(pwd));
                    res = await originalFetch(input, Object.assign({}, init, { headers: headers, credentials: init.credentials || 'same-origin' }));
                    err = await parseAntiBotError(res);
                    // 密码错可再试一次
                    if (res.status === 403 && err.code === 'ACTION_PASSWORD_MISMATCH') {
                        const pwd2 = await promptActionPassword();
                        if (pwd2 == null) return res;
                        pendingActionPassword = pwd2;
                        const anti3 = await buildAntiBotHeaders(method, pathname, bodyBytes);
                        Object.keys(anti3).forEach((k) => headers.set(k, anti3[k]));
                        headers.set('X-Action-Password', encodeActionPassword(pwd2));
                        res = await originalFetch(input, Object.assign({}, init, { headers: headers, credentials: init.credentials || 'same-origin' }));
                        err = await parseAntiBotError(res);
                    }
                } finally {
                    pendingActionPassword = '';
                }
            }

            if (res.status === 403 && err.code === 'CAPTCHA_REQUIRED') {
                const pass = await promptCaptchaChallenge();
                if (!pass) return res;
                captchaPass = pass;
                const anti3 = await buildAntiBotHeaders(method, pathname, bodyBytes);
                Object.keys(anti3).forEach((k) => headers.set(k, anti3[k]));
                headers.set('X-Captcha-Pass', pass);
                res = await originalFetch(input, Object.assign({}, init, { headers: headers, credentials: init.credentials || 'same-origin' }));
                err = await parseAntiBotError(res);
            }

            if (res.status === 429) {
                const msg = (err && err.message) || '检测到异常自动化操作，请稍后再试';
                alert(msg);
            }
            return res;
        };
    }

    function wrapForms() {
        if (!META.enabled()) return;
        document.addEventListener('submit', async function (e) {
            const form = e.target;
            if (!(form instanceof HTMLFormElement)) return;
            const method = (form.getAttribute('method') || 'GET').toUpperCase();
            if (!isWriteMethod(method)) return;
            let action = form.getAttribute('action') || window.location.pathname;
            const pathname = pathOnly(action);
            if (!isProtectedPath(pathname)) return;

            e.preventDefault();
            e.stopPropagation();

            const params = new URLSearchParams();
            const fd = new FormData(form);
            fd.forEach((v, k) => {
                if (typeof v === 'string') params.append(k, v);
            });
            const bodyStr = params.toString();
            const headers = {
                'Content-Type': 'application/x-www-form-urlencoded;charset=UTF-8'
            };
            const cookieToken = (document.cookie.match(/(?:^|; )XSRF-TOKEN=([^;]*)/) || [])[1];
            if (cookieToken) headers['X-XSRF-TOKEN'] = decodeURIComponent(cookieToken);

            try {
                const res = await window.fetch(pathname + (action.includes('?') ? action.slice(action.indexOf('?')) : ''), {
                    method: method,
                    headers: headers,
                    body: bodyStr,
                    credentials: 'same-origin',
                    redirect: 'follow'
                });
                if (res.redirected || res.ok) {
                    window.location.href = res.url || window.location.href;
                    return;
                }
                const err = await parseAntiBotError(res);
                alert((err && err.message) || ('请求失败：HTTP ' + res.status));
            } catch (err) {
                alert('提交失败：' + (err && err.message ? err.message : err));
            }
        }, true);
    }

    function boot() {
        if (!META.enabled()) return;
        installFetchGuard();
        wrapForms();
        const siteKey = META.siteKey();
        if (siteKey) ensureRecaptchaV3(siteKey).catch(() => {});
    }

    if (document.readyState === 'loading') {
        document.addEventListener('DOMContentLoaded', boot);
    } else {
        boot();
    }
})();
