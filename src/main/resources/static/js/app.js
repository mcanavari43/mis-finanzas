/*
 * Small progressive enhancements. Every page works without this script.
 */
(function () {
    'use strict';

    // Ask for confirmation before submitting forms that carry data-confirm
    // (e.g. deleting a transaction). The form still posts normally.
    document.addEventListener('submit', function (event) {
        var message = event.target.getAttribute('data-confirm');
        if (message && !window.confirm(message)) {
            event.preventDefault();
        }
    });

    // Desktop browsers step a focused number input on mouse wheel, so scrolling
    // the page could silently change an amount or installment count. Blur it
    // instead: the value stays and the wheel scrolls the page as expected.
    document.addEventListener('wheel', function (event) {
        var input = event.target;
        if (input === document.activeElement && input.matches && input.matches('input[type="number"]')) {
            input.blur();
        }
    }, { passive: true });

    // Show the chosen receipt file name inside the upload drop zone and, on
    // the upload form, submit right away: no extra "Extract" tap needed.
    document.addEventListener('change', function (event) {
        var input = event.target;
        if (!input.matches || !input.matches('input[type="file"]')) {
            return;
        }
        var hasFile = !!(input.files && input.files.length);
        var form = input.form;
        var label = form && form.querySelector('[data-file-name]');
        if (label) {
            label.textContent = hasFile ? input.files[0].name : '';
        }
        // A cancelled picker can fire "change" with no file: do nothing then.
        if (!hasFile || !form || !form.hasAttribute('data-loading-form')) {
            return;
        }
        if (typeof form.requestSubmit === 'function') {
            // Fires "submit", so the loading overlay and double-submit guard run.
            form.requestSubmit();
        } else if (form.getAttribute('aria-busy') !== 'true') {
            setLoading(form, true);
            form.submit();
        }
    });

    // Loading state for the receipt upload: extraction can take 5-15s, so
    // block double submits and show a progress overlay that announces itself.
    var SLOW_MESSAGE_DELAY_MS = 5000;
    var slowMessageTimer = null;

    function setLoading(form, loading) {
        var button = form.querySelector('[data-loading-button]');
        var overlay = form.querySelector('[data-loading-overlay]');
        var message = form.querySelector('[data-loading-message]');
        form.setAttribute('aria-busy', loading ? 'true' : 'false');
        if (button) {
            button.disabled = loading;
            button.classList.toggle('is-loading', loading);
        }
        if (overlay) {
            overlay.hidden = !loading;
        }
        window.clearTimeout(slowMessageTimer);
        slowMessageTimer = null;
        if (!message) {
            return;
        }
        if (!loading) {
            message.textContent = '';
            return;
        }
        // Set the text after unhiding so the live region announces it.
        message.textContent = message.getAttribute('data-message') || '';
        slowMessageTimer = window.setTimeout(function () {
            message.textContent = message.getAttribute('data-slow-message') || message.textContent;
        }, SLOW_MESSAGE_DELAY_MS);
    }

    document.addEventListener('submit', function (event) {
        var form = event.target;
        if (event.defaultPrevented || !form.hasAttribute || !form.hasAttribute('data-loading-form')) {
            return;
        }
        // "submit" only fires after native validation passed; still require a file.
        var file = form.querySelector('input[type="file"]');
        if (file && (!file.files || file.files.length === 0)) {
            return;
        }
        if (form.getAttribute('aria-busy') === 'true') {
            event.preventDefault();
            return;
        }
        setLoading(form, true);
    });

    // Back/forward cache (iPhone Safari) restores the page as it was left:
    // reset any upload form so the overlay is not stuck.
    window.addEventListener('pageshow', function (event) {
        var forms = document.querySelectorAll('[data-loading-form]');
        for (var i = 0; i < forms.length; i++) {
            setLoading(forms[i], false);
            // Clear the restored file so picking the same photo again still
            // fires "change" and auto-submits.
            if (event.persisted) {
                var file = forms[i].querySelector('input[type="file"]');
                var name = forms[i].querySelector('[data-file-name]');
                if (file) {
                    file.value = '';
                }
                if (name) {
                    name.textContent = '';
                }
            }
        }
    });

    // Category choice on the expense form: the "new category" name field only
    // shows (and is only submitted) while "+ New category" is selected. Without
    // this script both controls stay visible and a typed name wins.
    function isNewCategoryChosen(select) {
        var option = select.options[select.selectedIndex];
        return !!option && option.hasAttribute('data-new-category');
    }

    function syncNewCategoryField(select, focus) {
        var field = select.form && select.form.querySelector('[data-new-category-field]');
        var input = field && field.querySelector('input');
        if (!field || !input) {
            return;
        }
        var chosen = isNewCategoryChosen(select);
        field.hidden = !chosen;
        input.disabled = !chosen;
        if (chosen && focus) {
            input.focus();
        }
    }

    function initCategorySelects() {
        var selects = document.querySelectorAll('[data-category-select]');
        for (var i = 0; i < selects.length; i++) {
            syncNewCategoryField(selects[i], false);
        }
    }

    document.addEventListener('change', function (event) {
        var select = event.target;
        if (select.matches && select.matches('[data-category-select]')) {
            syncNewCategoryField(select, true);
        }
    });

    // Doughnut chart for the dashboard category breakdown. Each slice uses its
    // category's own colour slot (--cat-1 .. --cat-12 in app.css), read from the
    // CSS custom properties so the chart follows light/dark mode.
    var CATEGORY_SLOTS = 12;

    function cssVar(name) {
        return getComputedStyle(document.documentElement).getPropertyValue(name).trim();
    }

    function sliceColors(data) {
        return data.map(function (entry) {
            var slot = parseInt(entry.colorSlot, 10);
            // The "Others" slice (and anything without a valid slot) is neutral.
            if (entry.other || !(slot >= 1 && slot <= CATEGORY_SLOTS)) {
                return cssVar('--cat-other');
            }
            return cssVar('--cat-' + slot);
        });
    }

    function initCategoryChart() {
        var canvas = document.getElementById('categoryChart');
        var data = null;
        try {
            // JSON in an HTML-escaped data attribute: no inline script, so a strict CSP holds.
            data = canvas ? JSON.parse(canvas.getAttribute('data-breakdown') || '[]') : null;
        } catch (e) {
            data = null;
        }
        if (!canvas || !window.Chart || !Array.isArray(data) || data.length === 0) {
            return;
        }
        var chart = new window.Chart(canvas, {
            type: 'doughnut',
            data: {
                labels: data.map(function (entry) { return entry.categoryName; }),
                datasets: [{
                    data: data.map(function (entry) { return entry.percentage; }),
                    backgroundColor: sliceColors(data),
                    borderColor: cssVar('--surface'),
                    borderWidth: 3,
                    hoverOffset: 6
                }]
            },
            options: {
                responsive: true,
                maintainAspectRatio: true,
                cutout: '68%',
                plugins: {
                    legend: { display: false },
                    tooltip: {
                        callbacks: {
                            label: function (context) {
                                return ' ' + context.label + ': ' + context.parsed + '%';
                            }
                        }
                    }
                }
            }
        });

        var scheme = window.matchMedia('(prefers-color-scheme: dark)');
        var onSchemeChange = function () {
            var dataset = chart.data.datasets[0];
            dataset.backgroundColor = sliceColors(data);
            dataset.borderColor = cssVar('--surface');
            chart.update();
        };
        if (scheme.addEventListener) {
            scheme.addEventListener('change', onSchemeChange);
        } else if (scheme.addListener) {
            scheme.addListener(onSchemeChange);
        }
    }

    // Budget progress bars: widths set through the CSSOM, which a CSP without
    // 'unsafe-inline' styles allows (inline style attributes it would block).
    function initProgressBars() {
        var bars = document.querySelectorAll('.progress-fill[data-percent]');
        for (var i = 0; i < bars.length; i++) {
            var percent = Math.max(0, Math.min(100, parseInt(bars[i].getAttribute('data-percent'), 10) || 0));
            bars[i].style.width = percent + '%';
        }
    }

    // "Copy link" buttons (admin issued links): copy the text of the element named by
    // data-copy-target, which is already in the page. Nothing is fetched, logged or put in a URL.
    var COPY_FEEDBACK_MS = 3000;

    function selectText(field) {
        field.focus();
        if (typeof field.select === 'function') {
            field.select();
        }
        if (typeof field.setSelectionRange === 'function') {
            // iOS Safari ignores select() on read-only fields without an explicit range.
            field.setSelectionRange(0, field.value.length);
        }
    }

    function legacyCopy(field) {
        selectText(field);
        try {
            return document.execCommand('copy');
        } catch (e) {
            return false;
        }
    }

    document.addEventListener('click', function (event) {
        var button = event.target.closest ? event.target.closest('[data-copy-target]') : null;
        if (!button) {
            return;
        }
        var field = document.getElementById(button.getAttribute('data-copy-target'));
        if (!field) {
            return;
        }
        var status = button.parentNode.querySelector('[data-copy-status]');
        var text = field.value !== undefined ? field.value : field.textContent;
        var report = function (copied) {
            if (!copied) {
                // Leave the text selected so it can be copied by hand.
                selectText(field);
            }
            if (!status) {
                return;
            }
            status.textContent = button.getAttribute(copied ? 'data-copied-message' : 'data-copy-failed-message') || '';
            window.clearTimeout(status.copyTimer);
            status.copyTimer = window.setTimeout(function () {
                status.textContent = '';
            }, COPY_FEEDBACK_MS);
        };
        if (navigator.clipboard && typeof navigator.clipboard.writeText === 'function') {
            navigator.clipboard.writeText(text).then(function () {
                report(true);
            }, function () {
                report(legacyCopy(field));
            });
        } else {
            report(legacyCopy(field));
        }
    });

    // "Share..." buttons (admin issued links): the phone's own share sheet, only where the browser has
    // one. They ship hidden, so without JS or without navigator.share they never show.
    function initShareButtons() {
        if (typeof navigator.share !== 'function') {
            return;
        }
        document.querySelectorAll('[data-share-text]').forEach(function (button) {
            button.hidden = false;
            button.addEventListener('click', function () {
                // A cancelled or refused share rejects; there is nothing to report.
                navigator.share({ text: button.getAttribute('data-share-text') }).catch(function () {});
            });
        });
    }

    // Sign-up password field: a live "N characters to go" counter (code points, like the server's policy) and a
    // Show/Hide button for both password fields. Without JavaScript the counter stays empty and the button hidden;
    // the server-side checks stay authoritative either way.
    function initPasswordFields() {
        document.querySelectorAll('[data-password-input]').forEach(function (input) {
            var meter = document.querySelector('[data-password-meter]');
            var min = parseInt(input.getAttribute('minlength'), 10) || 12;
            if (meter) {
                var update = function () {
                    var missing = min - Array.from(input.value).length;
                    var ok = missing <= 0;
                    meter.classList.toggle('password-meter-ok', ok);
                    if (input.value === '') {
                        meter.textContent = '';
                    } else if (ok) {
                        meter.textContent = meter.getAttribute('data-ok');
                    } else if (missing === 1) {
                        meter.textContent = meter.getAttribute('data-remaining-one');
                    } else {
                        meter.textContent = meter.getAttribute('data-remaining').replace('%n', String(missing));
                    }
                };
                input.addEventListener('input', update);
                update();
            }
        });
        document.querySelectorAll('[data-password-toggle]').forEach(function (button) {
            var fields = (button.getAttribute('aria-controls') || '').split(' ')
                .map(function (id) { return document.getElementById(id); })
                .filter(function (field) { return field !== null; });
            if (fields.length === 0) {
                return;
            }
            button.hidden = false;
            button.addEventListener('click', function () {
                var show = fields[0].type === 'password';
                fields.forEach(function (field) { field.type = show ? 'text' : 'password'; });
                button.textContent = button.getAttribute(show ? 'data-hide' : 'data-show');
                button.setAttribute('aria-pressed', show ? 'true' : 'false');
            });
        });
    }

    // Dashboard "Install the app" card (data-install-card), rendered hidden. It is revealed in one variant only:
    // "android" once the browser offers its install prompt (beforeinstallprompt), "ios" in iOS Safari (manual
    // Share steps) or "ios-other" in other iOS browsers, which cannot add to the home screen. Never when the page
    // already runs as the installed app, nor after "Not now" (remembered per device: installing is per device).
    var INSTALL_DISMISSED_KEY = 'installCardDismissed';
    var deferredInstallPrompt = null;
    var revealAndroidInstall = null;

    function installCardDismissed() {
        try {
            return window.localStorage.getItem(INSTALL_DISMISSED_KEY) === '1';
        } catch (e) {
            return false;
        }
    }

    function rememberInstallCardDismissed() {
        try {
            window.localStorage.setItem(INSTALL_DISMISSED_KEY, '1');
        } catch (e) {
            // Storage blocked: the card just comes back on the next visit.
        }
    }

    function runningInstalled() {
        return (typeof window.matchMedia === 'function' && window.matchMedia('(display-mode: standalone)').matches)
            || window.navigator.standalone === true;
    }

    function installCardWanted() {
        return document.querySelector('[data-install-card]') !== null && !installCardDismissed() && !runningInstalled();
    }

    // 'ios' for iOS/iPadOS Safari, 'ios-other' for any other iOS browser, null elsewhere. iPadOS reports itself as
    // a Mac, so a touch-capable "MacIntel" counts as iOS too.
    function iosInstallVariant() {
        var ua = window.navigator.userAgent || '';
        var ios = /iPhone|iPad|iPod/.test(ua)
            || (window.navigator.platform === 'MacIntel' && window.navigator.maxTouchPoints > 1);
        if (!ios) {
            return null;
        }
        return /CriOS|FxiOS|EdgiOS|OPiOS|OPT\/|YaBrowser|DuckDuckGo|GSA\/|FBAN|FBAV|Instagram|Line\//.test(ua)
            ? 'ios-other' : 'ios';
    }

    // Registered right away (not on DOMContentLoaded) so an early prompt is not missed; app.js is deferred, so the
    // page is already parsed here. The browser's own install UI is only suppressed where the card replaces it.
    window.addEventListener('beforeinstallprompt', function (event) {
        if (!installCardWanted()) {
            return;
        }
        event.preventDefault();
        deferredInstallPrompt = event;
        if (revealAndroidInstall) {
            revealAndroidInstall();
        }
    });

    function initInstallCard() {
        var card = document.querySelector('[data-install-card]');
        if (!card) {
            return;
        }
        var hide = function () {
            card.hidden = true;
        };
        var reveal = function (variant) {
            card.querySelectorAll('[data-install-variant]').forEach(function (element) {
                element.hidden = element.getAttribute('data-install-variant') !== variant;
            });
            card.hidden = false;
        };
        var dismiss = card.querySelector('[data-install-dismiss]');
        if (dismiss) {
            dismiss.addEventListener('click', function () {
                rememberInstallCardDismissed();
                hide();
            });
        }
        var install = card.querySelector('[data-install-button]');
        if (install) {
            install.addEventListener('click', function () {
                var prompt = deferredInstallPrompt;
                deferredInstallPrompt = null;
                if (!prompt) {
                    hide();
                    return;
                }
                // The prompt can be used once; accepted or not, the card has done its job for this page view.
                new Promise(function (resolve) { resolve(prompt.prompt()); })
                    .then(function () { return prompt.userChoice; })
                    .catch(function () {})
                    .then(hide);
            });
        }
        window.addEventListener('appinstalled', function () {
            deferredInstallPrompt = null;
            hide();
        });
        if (!installCardWanted()) {
            return;
        }
        revealAndroidInstall = function () {
            reveal('android');
        };
        if (deferredInstallPrompt) {
            revealAndroidInstall();
            return;
        }
        var ios = iosInstallVariant();
        if (ios) {
            reveal(ios);
        }
    }

    // File downloads marked data-share-file (the ledger CSV). The iPhone/iPad home-screen app (navigator.standalone)
    // ignores "download" and opens the file in a preview with no way back. There, when it can share files, the file
    // is fetched and handed to the share sheet. Everywhere else (browser tabs, desktop, Android) the link stays a
    // plain download. Following the link is never a fallback in that app: it is the same dead end.
    var SHARE_FILE_TYPE = 'text/csv';
    var SHARE_FILE_FALLBACK_NAME = 'transactions.csv';
    var SHARE_FILE_TTL_MS = 60000;
    // Link -> { file, label, timer }: a file fetched but not yet shared, waiting for the "tap again" click.
    var sharedFiles = new WeakMap();

    function canShareFiles() {
        if (navigator.standalone !== true || typeof navigator.canShare !== 'function'
                || typeof navigator.share !== 'function' || typeof window.fetch !== 'function'
                || typeof window.File !== 'function') {
            return false;
        }
        try {
            return navigator.canShare({ files: [new File([''], SHARE_FILE_FALLBACK_NAME, { type: SHARE_FILE_TYPE })] });
        } catch (e) {
            return false;
        }
    }

    function sharedFileName(response) {
        var disposition = response.headers.get('Content-Disposition') || '';
        var match = /filename="?([^";]+)"?/i.exec(disposition);
        return match ? match[1] : SHARE_FILE_FALLBACK_NAME;
    }

    // One polite live region announces both the "tap again" hint (shown as the link label) and the error.
    function setShareStatus(text, isError) {
        var status = document.querySelector('[data-share-status]');
        if (!status) {
            return;
        }
        status.className = isError ? 'notice notice-error' : 'visually-hidden';
        status.textContent = text || '';
    }

    function resetShareLink(link) {
        var pending = sharedFiles.get(link);
        if (pending) {
            window.clearTimeout(pending.timer);
            link.textContent = pending.label;
            sharedFiles.delete(link);
        }
        link.removeAttribute('aria-busy');
    }

    function holdForAnotherTap(link, file) {
        var label = link.textContent;
        var again = link.getAttribute('data-share-again') || label;
        sharedFiles.set(link, {
            file: file,
            label: label,
            // An expired file is dropped, so the next tap fetches fresh data.
            timer: window.setTimeout(function () {
                resetShareLink(link);
                setShareStatus('', false);
            }, SHARE_FILE_TTL_MS)
        });
        link.textContent = again;
        setShareStatus(again, false);
    }

    function shareFailed(link) {
        resetShareLink(link);
        setShareStatus(link.getAttribute('data-share-failed'), true);
    }

    // aria-busy is never held across share(): on some iOS versions its promise never settles, and the guard
    // would then block every later tap. A second share() while the sheet is open rejects with
    // InvalidStateError, which is ignored, so a file is never shared twice.
    function shareFile(link, file) {
        link.removeAttribute('aria-busy');
        navigator.share({ files: [file] }).then(function () {
            resetShareLink(link);
        }, function (error) {
            var name = error && error.name;
            if (name === 'AbortError') {
                // The sheet was dismissed: nothing to report.
                resetShareLink(link);
            } else if (name === 'NotAllowedError' && !sharedFiles.has(link)) {
                // iOS wants share() inside the tap's user activation and the fetch can outlast it. Keep the
                // file and ask for one more tap, which shares it with no wait in between.
                holdForAnotherTap(link, file);
            } else if (name !== 'InvalidStateError') {
                shareFailed(link);
            }
        });
    }

    document.addEventListener('click', function (event) {
        var link = event.target.closest ? event.target.closest('a[data-share-file]') : null;
        if (!link || !canShareFiles()) {
            return;
        }
        event.preventDefault();
        if (link.getAttribute('aria-busy') === 'true') {
            return;
        }
        setShareStatus('', false);
        var pending = sharedFiles.get(link);
        if (pending) {
            // The "tap again" click: share() runs right away, inside this tap's fresh activation.
            shareFile(link, pending.file);
            return;
        }
        link.setAttribute('aria-busy', 'true');
        window.fetch(link.href, { credentials: 'same-origin' }).then(function (response) {
            // An expired session redirects to /login, which fetch follows to a 200: never share that page as the CSV.
            var type = (response.headers.get('Content-Type') || '').toLowerCase();
            if (!response.ok || response.redirected || type.indexOf(SHARE_FILE_TYPE) !== 0) {
                throw new Error('HTTP ' + response.status);
            }
            return response.blob().then(function (blob) {
                return new File([blob], sharedFileName(response), { type: SHARE_FILE_TYPE });
            });
        }).then(function (file) {
            shareFile(link, file);
        }, function () {
            shareFailed(link);
        });
    });

    // Coming back from the back-forward cache: drop a waiting file, the data may have changed meanwhile.
    window.addEventListener('pageshow', function () {
        document.querySelectorAll('a[data-share-file]').forEach(resetShareLink);
        setShareStatus('', false);
    });

    // Which way the admin handed an invitation on: a click on a button marked data-share-channel (WhatsApp, mail,
    // the share sheet) inside a card marked data-share-url tells the server, fire and forget. The links stay
    // direct and are never delayed. Only the channel and the CSRF token of the page are sent; the invitation id
    // is in the URL, and neither the token nor the link ever leaves the page this way.
    document.addEventListener('click', function (event) {
        var button = event.target.closest ? event.target.closest('[data-share-channel]') : null;
        var card = button && button.closest('[data-share-url]');
        if (!card || typeof window.fetch !== 'function') {
            return;
        }
        var body = 'ch=' + encodeURIComponent(button.getAttribute('data-share-channel'))
            + '&_csrf=' + encodeURIComponent(card.getAttribute('data-csrf') || '');
        try {
            window.fetch(card.getAttribute('data-share-url'), {
                method: 'POST',
                headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
                body: body,
                credentials: 'same-origin',
                keepalive: true
            }).catch(function () {});
        } catch (e) {
            // Nothing to report: the share itself already happened.
        }
    });

    // The "+" menu of the tab bar is a plain <details> and works without this. Escape and a tap
    // elsewhere close it, and so does coming back to the page from the back-forward cache.
    function closeAddMenus(except) {
        document.querySelectorAll('details.tab-menu[open]').forEach(function (menu) {
            if (menu !== except) {
                menu.open = false;
            }
        });
    }
    document.addEventListener('click', function (event) {
        closeAddMenus(event.target.closest ? event.target.closest('details.tab-menu') : null);
    });
    document.addEventListener('keydown', function (event) {
        var menu = event.key === 'Escape' && document.querySelector('details.tab-menu[open]');
        if (menu) {
            menu.open = false;
            menu.querySelector('summary').focus();
        }
    });
    window.addEventListener('pageshow', function () {
        closeAddMenus(null);
    });

    // The viewer's time zone, for the dates the server prints: the browser's IANA name in a "tz" cookie
    // (technical, one year, no HttpOnly needed). It is written only when it differs from the current
    // value, so a normal visit sets nothing. The server validates it and falls back to its default.
    var TZ_COOKIE = 'tz';
    var TZ_MAX_AGE_SECONDS = 365 * 24 * 60 * 60;

    function readCookie(name) {
        var parts = document.cookie ? document.cookie.split('; ') : [];
        for (var i = 0; i < parts.length; i++) {
            var separator = parts[i].indexOf('=');
            if (separator > 0 && parts[i].substring(0, separator) === name) {
                return parts[i].substring(separator + 1);
            }
        }
        return '';
    }

    function syncTimeZoneCookie() {
        var zone = '';
        try {
            zone = Intl.DateTimeFormat().resolvedOptions().timeZone || '';
        } catch (e) {
            return;
        }
        if (!zone || zone === readCookie(TZ_COOKIE)) {
            return;
        }
        document.cookie = TZ_COOKIE + '=' + zone + '; Path=/; Max-Age=' + TZ_MAX_AGE_SECONDS + '; SameSite=Lax'
            + (window.location.protocol === 'https:' ? '; Secure' : '');
    }

    // Analytics: data-before-send on the tracker script names this hook, called with every payload before it is
    // sent. The page url keeps only the standard campaign keys (utm_*) of its query string and loses its hash; every
    // other parameter (a token, an email, an id) is dropped. The tracker is also told to exclude the query string
    // on every page except the allowlisted public landing pages (data-exclude-search), so a token url is safe even
    // if this file fails to load. A same-origin referrer is emptied (it can carry a one-time token, e.g.
    // /register?token=) and an external one is cut to origin and path. Always returns the payload, so it never
    // blocks a send.
    var CAMPAIGN_KEYS = ['utm_source', 'utm_medium', 'utm_campaign', 'utm_term', 'utm_content'];

    function urlWithCampaignQuery(value) {
        if (typeof value !== 'string') {
            return value;
        }
        var cut = value.search(/[?#]/);
        if (cut < 0) {
            return value;
        }
        var base = value.slice(0, cut);
        if (value.charAt(cut) !== '?') {
            return base;
        }
        var query = value.slice(cut + 1);
        var hash = query.indexOf('#');
        if (hash >= 0) {
            query = query.slice(0, hash);
        }
        var kept = query.split('&').filter(function (pair) {
            var eq = pair.indexOf('=');
            var key = eq < 0 ? pair : pair.slice(0, eq);
            return eq > 0 && eq < pair.length - 1 && CAMPAIGN_KEYS.indexOf(key) >= 0;
        });
        return kept.length ? base + '?' + kept.join('&') : base;
    }

    function cleanReferrer(value) {
        if (typeof value !== 'string' || !value) {
            return '';
        }
        try {
            var ref = new URL(value, window.location.href);
            return ref.origin === window.location.origin ? '' : ref.origin + ref.pathname;
        } catch (ignored) {
            return '';
        }
    }

    /**
     * Reports the funnel event the server flashed for this page (a name only, no data). The tracker script is
     * deferred after this file, so it is waited for a few seconds and given up on silently (blocked, disabled,
     * Do Not Track): analytics must never affect the page.
     */
    var MAX_TRACKER_WAIT_TRIES = 20;

    function fireAnalyticsEvent() {
        try {
            var meta = document.querySelector('meta[name="analytics-event"]');
            var name = meta ? meta.getAttribute('content') : null;
            if (!name || !/^[a-z0-9-]{1,40}$/.test(name)) {
                return;
            }
            var tries = 0;
            (function send() {
                try {
                    if (window.umami && typeof window.umami.track === 'function') {
                        window.umami.track(name);
                    } else if (++tries < MAX_TRACKER_WAIT_TRIES) {
                        setTimeout(send, 250);
                    }
                } catch (e) {
                    // Analytics must never break the page.
                }
            })();
        } catch (e) {
            // Analytics must never break the page.
        }
    }

    window.mfAnalyticsBeforeSend = function (type, payload) {
        if (payload) {
            payload.url = urlWithCampaignQuery(payload.url);
            payload.referrer = cleanReferrer(payload.referrer);
        }
        return payload;
    };

    document.addEventListener('DOMContentLoaded', fireAnalyticsEvent);
    document.addEventListener('DOMContentLoaded', syncTimeZoneCookie);
    document.addEventListener('DOMContentLoaded', initCategoryChart);
    document.addEventListener('DOMContentLoaded', initProgressBars);
    document.addEventListener('DOMContentLoaded', initCategorySelects);
    document.addEventListener('DOMContentLoaded', initShareButtons);
    document.addEventListener('DOMContentLoaded', initPasswordFields);
    document.addEventListener('DOMContentLoaded', initInstallCard);
})();
