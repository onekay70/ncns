/* API plumbing: jQuery AJAX wrapper (auth header comes from $.ajaxSetup in auth.js),
 * RFC 9457 problem parsing, toasts and inline alerts. */

import { $, el, state } from './core.js';

let unauthorizedHandler = function () {};

/** Wires the 401 handler (auth.js handleUnauthorized) without an api -> auth import cycle. */
export function setUnauthorizedHandler(handler) {
    unauthorizedHandler = typeof handler === "function" ? handler : function () {};
}

function notifyUnauthorized() {
    unauthorizedHandler();
}

/* ---------------------------------------------------------------------
 * AJAX + problem responses + toasts
 * ------------------------------------------------------------------- */
export function apiAjax(options) {
    var opts = $.extend({ dataType: 'json', timeout: 20000 }, options);
    var skipAuthRedirect = opts.skipAuthRedirect === true;
    delete opts.skipAuthRedirect;
    if (opts.cache === false) {
        // jQuery's cache:false appends a `_` query parameter, which the
        // Universal Data API rejects as unknown. Ask for revalidation via
        // headers instead and keep the query string clean.
        opts.cache = true;
        opts.headers = $.extend({ 'Cache-Control': 'no-cache', 'Pragma': 'no-cache' }, opts.headers || {});
    }
    var jqXHR = $.ajax(opts);
    // Any expired/revoked token sends the user back to the sign-in screen.
    jqXHR.fail(function (xhr) {
        if (!skipAuthRedirect && xhr && xhr.status === 401) {
            notifyUnauthorized();
            return;
        }
        // Virtual waiting room: an un-admitted API call answers 429 with a `queue` payload.
        // Send the visitor to the waiting room page so they can watch their position.
        if (!skipAuthRedirect && xhr && xhr.status === 429 && queueWaitingPayload(xhr)) {
            window.location.assign('/queue.html');
        }
    });
    return jqXHR;
}

function queueWaitingPayload(xhr) {
    var data = xhr ? xhr.responseJSON : null;
    if (!data && xhr && xhr.responseText) {
        try {
            data = JSON.parse(xhr.responseText);
        } catch (ignored) {
            data = null;
        }
    }
    return !!(data && typeof data === 'object' && data.queue && typeof data.queue === 'object'
        && data.queue.enabled !== false && data.queue.admitted === false);
}

export function problemFromXhr(xhr) {
    var data = xhr ? xhr.responseJSON : null;
    if (!data && xhr && xhr.responseText) {
        try {
            data = JSON.parse(xhr.responseText);
        } catch (ignored) {
            data = null;
        }
    }
    if (!data || typeof data !== 'object') {
        data = {};
    }
    var messages = [];
    if (Array.isArray(data.errors)) {
        messages = data.errors.map(String);
    } else if (data.detail) {
        messages = [String(data.detail)];
    } else if (data.title) {
        messages = [String(data.title)];
    } else if (xhr && xhr.status === 0) {
        messages = ['Network error — the server did not respond.'];
    } else {
        messages = ['Request failed (HTTP ' + (xhr ? xhr.status : '?') + ').'];
    }
    return {
        title: data.title ? String(data.title) : 'Request failed',
        status: data.status || (xhr ? xhr.status : 0),
        messages: messages
    };
}

export function showToast(message, isError) {
    if (!state.auth.user) {
        return;
    }
    var $toast = el('div', 'toast-card' + (isError ? ' is-error' : ''));
    $toast.append(el('span', 'toast-mark').text(isError ? '!' : '✓'));
    $toast.append(el('span').text(message));
    $('#toastContainer').append($toast);
    window.setTimeout(function () {
        $toast.fadeOut(220, function () {
            $toast.remove();
        });
    }, 3600);
}

export function fillAlert($alert, title, messages) {
    $alert.empty().removeClass('d-none alert-danger alert-success alert-info alert-warning');
    $alert.addClass(title && title.kind ? 'alert-' + title.kind : 'alert-danger');
    var heading = title && title.text !== undefined ? title.text : title;
    if (heading) {
        $alert.append(el('strong').text(String(heading)));
    }
    if (Array.isArray(messages) && messages.length) {
        var $list = el('ul').addClass('mb-0');
        messages.forEach(function (message) {
            $list.append(el('li').text(String(message)));
        });
        $alert.append($list);
    }
}
