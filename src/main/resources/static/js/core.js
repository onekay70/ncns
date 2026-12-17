
/* NoCode Workspace UI - shared state and DOM helpers.
 *
 * Loaded as a native ES module; jQuery and Bootstrap are local classic scripts.
 */
export const $ = window.jQuery;

export const FIELD_TYPES = ['string', 'text', 'integer', 'decimal', 'boolean', 'date', 'datetime', 'jsonb', 'file', 'image', 'relation'];
export const UPLOAD_MAX_BYTES = 10 * 1024 * 1024;
export const UPLOAD_ACCEPT = {
    file: '.pdf,.png,.jpg,.jpeg,.docx,.xlsx,application/pdf,image/png,image/jpeg,application/vnd.openxmlformats-officedocument.wordprocessingml.document,application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
    image: 'image/png,image/jpeg,.png,.jpg,.jpeg'
};
export const RESERVED_FIELD_NAMES = ['id', 'created_at', 'updated_at', 'deleted_at', 'workflow_status', 'workflow_remarks', 'ctid', 'xmin', 'xmax', 'cmin', 'cmax', 'tableoid'];
export const MODULE_NAME_RE = /^[a-z][a-z0-9_]{1,47}$/;
export const FIELD_NAME_RE = /^[a-z][a-z0-9_]{1,50}$/;
export const WORKFLOW_STATE_RE = /^[A-Z][A-Z0-9_]{0,49}$/;
export const ROLE_CODE_RE = /^[A-Za-z][A-Za-z0-9_]{0,63}$/;
export const USERNAME_RE = /^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$/;
export const EMAIL_RE = /^[^@\s]+@[^@\s]+$/;
export const PERMISSION_FLAGS = [
    { key: 'canCreate', label: 'Create' },
    { key: 'canRead', label: 'Read' },
    { key: 'canUpdate', label: 'Update' },
    { key: 'canDelete', label: 'Delete' }
];
export const PERMISSION_KEYS = PERMISSION_FLAGS.map(function (flag) { return flag.key; });
export const MAX_WORKFLOW_TRANSITIONS = 50;
export const DEFAULT_WORKFLOW_STATUS = 'DRAFT';
export const numberFormat = new Intl.NumberFormat();
export const TOKEN_KEY = 'nocode.jwt';
export const LOGIN_URL = '/api/auth/login';
export const NO_PERMISSION = { canCreate: false, canRead: false, canUpdate: false, canDelete: false };

export const state = {
    auth: {
        user: null,
        permissions: {}
    },
    modules: [],
    modulesByName: {},
    modulesLoaded: false,
    modulesRequest: null,
    data: null,
    record: null,
    pendingDelete: null,
    pendingTransition: null,
    audit: null,
    studio: null,
    access: null,
    dashboard: null,
    lookups: {}
};

/* ---------------------------------------------------------------------
 * Small DOM helpers (never inject data with HTML strings)
 * ------------------------------------------------------------------- */
export function el(tag, className) {
    var $node = $(document.createElement(tag));
    if (className) {
        $node.addClass(className);
    }
    return $node;
}

export function pad2(value) {
    return String(value).padStart(2, '0');
}

export function initialOf(value) {
    var text = String(value || '?').trim();
    return text ? text.charAt(0).toUpperCase() : '?';
}

export function trimText(value, max) {
    var text = value === null || value === undefined ? '' : String(value);
    return text.length > max ? text.slice(0, max) + '…' : text;
}

export function toLocalDateTimeInput(value) {
    if (!value) {
        return '';
    }
    var date = new Date(value);
    if (isNaN(date.getTime())) {
        return '';
    }
    return date.getFullYear() + '-' + pad2(date.getMonth() + 1) + '-' + pad2(date.getDate())
        + 'T' + pad2(date.getHours()) + ':' + pad2(date.getMinutes());
}

export function formatDateTime(value) {
    if (!value) {
        return '';
    }
    var date = new Date(value);
    if (isNaN(date.getTime())) {
        return String(value);
    }
    return date.toLocaleString([], {
        year: 'numeric', month: 'short', day: '2-digit', hour: '2-digit', minute: '2-digit'
    });
}

export function formatNumber(value) {
    var num = Number(value);
    if (!isFinite(num)) {
        return String(value);
    }
    return numberFormat.format(num);
}

export function modalFor(element) {
    return bootstrap.Modal.getOrCreateInstance(element);
}
