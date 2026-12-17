/* App Studio, AI App Generator modal and blueprint bundle export/import. */

import {
    $,
    DEFAULT_WORKFLOW_STATUS,
    el,
    FIELD_NAME_RE,
    FIELD_TYPES,
    formatNumber,
    MAX_WORKFLOW_TRANSITIONS,
    modalFor,
    MODULE_NAME_RE,
    pad2,
    RESERVED_FIELD_NAMES,
    ROLE_CODE_RE,
    state,
    toLocalDateTimeInput,
    WORKFLOW_STATE_RE,
} from './core.js';
import { can, getToken, handleUnauthorized, isSuperAdmin } from './auth.js';
import { apiAjax, fillAlert, problemFromXhr, showToast } from './api.js';
import { loadModules } from './datatable.js';
import { navigate } from './main.js';

/* ---------------------------------------------------------------------
 * App Studio (visual module builder)
 * ------------------------------------------------------------------- */
export function blankField() {
    return {
        name: '', label: '', type: 'string', required: false, unique: false,
        maxLength: '', relationModule: '', relationDisplayField: '', options: '', defaultValue: '', locked: false
    };
}

export function blankTransition() {
    return {
        action: '', label: '', from: '', to: '', allowedRoles: '',
        notifyRoles: '', webhookUrl: '', requireRemarks: false
    };
}

export function transitionNotificationsFromSchema(item) {
    var notifications = item && item.notifications && typeof item.notifications === 'object' ? item.notifications : null;
    if (!notifications) {
        return { notifyRoles: '', webhookUrl: '' };
    }
    return {
        notifyRoles: Array.isArray(notifications.notifyRoles) ? notifications.notifyRoles.join(', ') : '',
        webhookUrl: notifications.webhookUrl ? String(notifications.webhookUrl) : ''
    };
}

function uniqueList(values) {
    var result = [];
    values.forEach(function (value) {
        var trimmed = String(value || '').trim();
        if (trimmed && result.indexOf(trimmed) < 0) {
            result.push(trimmed);
        }
    });
    return result;
}

/* Mirrors the server-side notification rules so obvious mistakes are caught before deploy. */
function transitionWebhookProblem(url) {
    if (url.length > 2048) {
        return 'webhook URL must be at most 2048 characters.';
    }
    if (/\s/.test(url)) {
        return 'webhook URL must not contain spaces.';
    }
    if (!/^https?:\/\//i.test(url)) {
        return 'webhook URL must start with http:// or https://.';
    }
    var parsed;
    try {
        parsed = new URL(url);
    } catch (ignored) {
        return 'webhook URL is not a valid URL.';
    }
    if (!parsed.hostname) {
        return 'webhook URL must include a host.';
    }
    if (parsed.username || parsed.password) {
        return 'webhook URL must not include a username or password.';
    }
    return '';
}

export function workflowStateFromModule(module) {
    var wf = module && module.workflow;
    if (!wf || wf.enabled === false || !Array.isArray(wf.transitions) || !wf.transitions.length) {
        return {
            enabled: false,
            initialStatus: wf && wf.initialStatus ? String(wf.initialStatus) : DEFAULT_WORKFLOW_STATUS,
            transitions: [blankTransition()]
        };
    }
    return {
        enabled: true,
        initialStatus: wf.initialStatus ? String(wf.initialStatus) : DEFAULT_WORKFLOW_STATUS,
        transitions: wf.transitions.map(function (item) {
            var alerts = transitionNotificationsFromSchema(item);
            return {
                action: item.action || '',
                label: item.label || '',
                from: item.from || '',
                to: item.to || '',
                allowedRoles: Array.isArray(item.allowedRoles) ? item.allowedRoles.join(', ') : '',
                notifyRoles: alerts.notifyRoles,
                webhookUrl: alerts.webhookUrl,
                requireRemarks: !!item.requireRemarks
            };
        })
    };
}

export function slugifyModule(text) {
    var slug = String(text || '').toLowerCase()
        .replace(/[^a-z0-9]+/g, '_')
        .replace(/_+/g, '_')
        .replace(/^_+|_+$/g, '');
    if (slug && !/^[a-z]/.test(slug)) {
        slug = 'm_' + slug;
    }
    if (slug.length > 47) {
        slug = slug.slice(0, 47).replace(/_+$/, '');
    }
    return slug;
}

export function optionsToText(options) {
    if (!Array.isArray(options) || !options.length) {
        return '';
    }
    return options.map(function (option) {
        if (option !== null && typeof option === 'object' && !Array.isArray(option)) {
            var value = option.value === null || option.value === undefined ? '' : option.value;
            var label = option.label === null || option.label === undefined ? '' : option.label;
            return String(label) !== '' && String(label) !== String(value) ? value + '=' + label : String(value);
        }
        return String(option);
    }).join(', ');
}

export function defaultValueToText(field) {
    if (field.defaultValue === null || field.defaultValue === undefined) {
        return '';
    }
    if (field.type === 'boolean') {
        return field.defaultValue === true ? 'true' : 'false';
    }
    if (field.type === 'jsonb') {
        try {
            return JSON.stringify(field.defaultValue, null, 2);
        } catch (ignored) {
            return '';
        }
    }
    if (field.type === 'datetime') {
        return toLocalDateTimeInput(field.defaultValue);
    }
    return String(field.defaultValue);
}

export function fieldStateFromBlueprint(field) {
    return {
        name: field.name || '',
        label: field.label || '',
        type: FIELD_TYPES.indexOf(field.type) >= 0 ? field.type : 'string',
        required: !!field.required,
        unique: !!field.unique,
        maxLength: field.maxLength === null || field.maxLength === undefined ? '' : String(field.maxLength),
        relationModule: field.relationModule || '',
        relationDisplayField: field.relationDisplayField || '',
        options: optionsToText(field.options),
        defaultValue: defaultValueToText(field),
        locked: false
    };
}

export function ensureStudioReady() {
    if (!state.studio) {
        initStudioNew();
    } else {
        renderStudioFields();
        renderStudioWorkflow();
        updateStudioPreview();
    }
}

export function initStudioNew() {
    state.studio = {
        isUpdate: false, originalName: null, moduleName: '', label: '', softDelete: true,
        nameTouched: false, fields: [blankField()],
        workflow: { enabled: false, initialStatus: DEFAULT_WORKFLOW_STATUS, transitions: [blankTransition()] }
    };
    $('#studioModuleName').prop('disabled', false).val('');
    $('#studioLabel').val('');
    $('#studioSoftDelete').prop('checked', true);
    $('#studioLoadSelect').val('');
    $('#studioModeNote').addClass('d-none').text('');
    clearStudioFeedback();
    renderStudioFields();
    renderStudioWorkflow();
    updateStudioPreview();
}

export function loadStudioFromSchema(module, isUpdate) {
    var fields = (module.fields || []).map(function (field) {
        var item = fieldStateFromBlueprint(field);
        item.locked = !!isUpdate;
        return item;
    });
    if (!fields.length) {
        fields.push(blankField());
    }
    state.studio = {
        isUpdate: !!isUpdate,
        originalName: module.moduleName,
        moduleName: module.moduleName || '',
        label: module.label || '',
        softDelete: module.softDelete !== false,
        nameTouched: true,
        fields: fields,
        workflow: workflowStateFromModule(module)
    };
    $('#studioModuleName').prop('disabled', !!isUpdate).val(state.studio.moduleName);
    $('#studioLabel').val(state.studio.label);
    $('#studioSoftDelete').prop('checked', state.studio.softDelete);
    $('#studioLoadSelect').val(isUpdate ? module.moduleName : '');
    var $note = $('#studioModeNote');
    if (isUpdate) {
        $note.removeClass('d-none').text('Updating an existing module. Field order, labels and options can change, and new fields can be added. Existing storage settings are locked because schema updates are additive.');
    } else {
        $note.addClass('d-none').text('');
    }
    clearStudioFeedback();
    renderStudioFields();
    renderStudioWorkflow();
    updateStudioPreview();
}

export function loadStudioModule(moduleName) {
    if (!isSuperAdmin()) {
        showToast('App Studio is only available to SUPER_ADMIN users.', true);
        return;
    }
    var module = state.modulesByName[moduleName];
    if (!module) {
        showToast('Module "' + moduleName + '" was not found.', true);
        return;
    }
    loadStudioFromSchema(module, true);
}

export function clearStudioFeedback() {
    $('#studioFeedback').addClass('d-none').empty().removeClass('alert-danger alert-success alert-info alert-warning');
}

export function showStudioFeedback(kind, heading, messages) {
    fillAlert($('#studioFeedback'), { kind: kind, text: heading }, messages);
}

export function studioFieldVisible(type, prop) {
    switch (prop) {
        case 'maxLength':
            return type === 'string' || type === 'text';
        case 'relationModule':
        case 'relationDisplayField':
            return type === 'relation';
        case 'options':
            return type !== 'relation' && type !== 'jsonb' && type !== 'file' && type !== 'image';
        case 'defaultValue':
            return type !== 'relation' && type !== 'file' && type !== 'image';
        default:
            return true;
    }
}

export function renderStudioFields() {
    var studio = state.studio;
    if (!studio) {
        return;
    }
    var $wrap = $('#studioFields').empty();
    studio.fields.forEach(function (field, index) {
        $wrap.append(buildStudioFieldCard(field, index));
    });
    $('#studioFieldCount').text(String(studio.fields.length));
    $('#studioNoFields').toggleClass('d-none', studio.fields.length > 0);
    var hasLocked = studio.fields.some(function (field) {
        return field.locked;
    });
    $('#studioFields').toggleClass('has-locked', hasLocked);
}

export function buildStudioTransitionRow(transition, index) {
    var $row = el('div', 'wf-transition-row');
    $row.attr('data-index', index);
    function textCell(prop, label, placeholder, value, maxlength) {
        var $cell = el('div', 'wf-cell').attr('data-label', label);
        var $input = el('input', 'form-control form-control-sm')
            .attr('type', 'text')
            .attr('data-wf-prop', prop)
            .attr('aria-label', 'Transition ' + (index + 1) + ' ' + label.toLowerCase())
            .attr('placeholder', placeholder)
            .attr('autocomplete', 'off')
            .attr('spellcheck', 'false');
        if (maxlength) {
            $input.attr('maxlength', maxlength);
        }
        $input.val(value === null || value === undefined ? '' : String(value));
        $cell.append($input);
        return $cell;
    }
    $row.append(textCell('action', 'Action', 'SUBMIT', transition.action, 50));
    $row.append(textCell('label', 'Label', 'Hantar Semakan', transition.label, 160));
    $row.append(textCell('from', 'From', 'DRAFT', transition.from, 50));
    $row.append(textCell('to', 'To', 'PENDING_REVIEW', transition.to, 50));
    $row.append(textCell('allowedRoles', 'Allowed roles', 'MAKER, SUPER_ADMIN', transition.allowedRoles, 400));
    $row.append(textCell('notifyRoles', 'Notify roles', 'APPROVER, SUPER_ADMIN', transition.notifyRoles, 400));
    $row.append(textCell('webhookUrl', 'Webhook URL', 'https://hooks.example.test/notify', transition.webhookUrl, 2048));

    var $remarksCell = el('div', 'wf-cell wf-cell-check').attr('data-label', 'Remarks');
    var $checkWrap = el('div', 'form-check');
    var checkId = 'sf-wf-' + index + '-remarks';
    var $check = el('input', 'form-check-input')
        .attr('type', 'checkbox')
        .attr('id', checkId)
        .attr('data-wf-prop', 'requireRemarks')
        .attr('aria-label', 'Transition ' + (index + 1) + ' requires remarks');
    $check.prop('checked', !!transition.requireRemarks);
    $checkWrap.append($check);
    $checkWrap.append(el('label', 'form-check-label').attr('for', checkId).text('Required'));
    $remarksCell.append($checkWrap);
    $row.append($remarksCell);

    var $removeCell = el('div', 'wf-cell wf-cell-remove');
    $removeCell.append(el('button', 'tool-btn is-danger')
        .attr('type', 'button')
        .attr('data-transition-remove', '1')
        .attr('title', 'Remove transition')
        .attr('aria-label', 'Remove transition ' + (index + 1))
        .text('×'));
    $row.append($removeCell);
    return $row;
}

export function renderStudioWorkflow() {
    var studio = state.studio;
    if (!studio) {
        return;
    }
    if (!studio.workflow) {
        studio.workflow = {
            enabled: false,
            initialStatus: DEFAULT_WORKFLOW_STATUS,
            transitions: [blankTransition()]
        };
    }
    var workflow = studio.workflow;
    var enabled = !!workflow.enabled;
    $('#studioWorkflowEnabled').prop('checked', enabled);
    $('#studioWorkflowInitialStatus').val(workflow.initialStatus || DEFAULT_WORKFLOW_STATUS).prop('disabled', !enabled);
    $('#studioWorkflowEditor').toggleClass('d-none', !enabled);
    $('#studioWorkflowOffNote').toggleClass('d-none', enabled);
    var $wrap = $('#studioTransitions').empty();
    var transitions = Array.isArray(workflow.transitions) ? workflow.transitions : [];
    transitions.forEach(function (transition, index) {
        $wrap.append(buildStudioTransitionRow(transition, index));
    });
    $('#studioTransitionCount').text(String(transitions.length));
}

export function controlId(prefix, index) {
    return 'sf-' + index + '-' + prefix;
}

export function buildStudioFieldCard(field, index) {
    var locked = !!field.locked;
    var type = field.type || 'string';
    var $card = el('div', 'field-card' + (locked ? ' is-locked' : ''));
    $card.attr('data-index', index);

    // Card head
    var $head = el('div', 'field-card-head');
    $head.append(el('span', 'field-number').text(pad2(index + 1)));
    $head.append(el('span', 'field-kind').text(type + (locked ? ' · locked' : '')));
    $head.append(el('span', 'field-lock-note').text(locked ? 'Existing field — label, options and order remain editable' : ''));
    var $tools = el('div', 'field-tools');
    var $up = el('button', 'tool-btn').attr('type', 'button').attr('data-field-action', 'up')
        .attr('title', 'Move up').attr('aria-label', 'Move field up').text('↑');
    if (index === 0) {
        $up.prop('disabled', true);
    }
    var $down = el('button', 'tool-btn').attr('type', 'button').attr('data-field-action', 'down')
        .attr('title', 'Move down').attr('aria-label', 'Move field down').text('↓');
    if (index === state.studio.fields.length - 1) {
        $down.prop('disabled', true);
    }
    $tools.append($up).append($down);
    if (!locked) {
        $tools.append(el('button', 'tool-btn is-danger').attr('type', 'button').attr('data-field-action', 'remove')
            .attr('title', 'Remove field').attr('aria-label', 'Remove field').text('×'));
    }
    $head.append($tools);
    $card.append($head);

    var $grid = el('div', 'field-grid');

    // Name
    var $name = el('div', 'field-control fc-name');
    $name.append(el('label', 'mini-label').attr('for', controlId('name', index)).text('Field name'));
    var $nameInput = el('input', 'form-control form-control-sm').attr('type', 'text')
        .attr('id', controlId('name', index)).attr('data-prop', 'name')
        .attr('placeholder', 'e.g. nama_vendor').attr('autocomplete', 'off')
        .attr('spellcheck', 'false').attr('maxlength', '51').val(field.name);
    if (locked) {
        $nameInput.prop('disabled', true);
    }
    $name.append($nameInput);
    $grid.append($name);

    // Label
    var $label = el('div', 'field-control fc-label');
    $label.append(el('label', 'mini-label').attr('for', controlId('label', index)).text('Label'));
    $label.append(el('input', 'form-control form-control-sm').attr('type', 'text')
        .attr('id', controlId('label', index)).attr('data-prop', 'label')
        .attr('placeholder', 'Shown in forms').attr('autocomplete', 'off')
        .attr('maxlength', '160').val(field.label));
    $grid.append($label);

    // Type
    var $type = el('div', 'field-control fc-type');
    $type.append(el('label', 'mini-label').attr('for', controlId('type', index)).text('Type'));
    var $typeSelect = el('select', 'form-select form-select-sm')
        .attr('id', controlId('type', index)).attr('data-prop', 'type');
    FIELD_TYPES.forEach(function (optionType) {
        $typeSelect.append(el('option').attr('value', optionType).text(optionType));
    });
    $typeSelect.val(type);
    if (locked) {
        $typeSelect.prop('disabled', true);
    }
    $type.append($typeSelect);
    $grid.append($type);

    // Required switch
    var $required = el('div', 'field-control fc-required');
    var $requiredWrap = el('div', 'field-switch form-check form-switch');
    var $requiredInput = el('input', 'form-check-input').attr('type', 'checkbox').attr('role', 'switch')
        .attr('id', controlId('required', index)).attr('data-prop', 'required')
        .prop('checked', !!field.required);
    if (locked) {
        $requiredInput.prop('disabled', true);
    }
    $requiredWrap.append($requiredInput);
    $requiredWrap.append(el('label', 'form-check-label').attr('for', controlId('required', index)).text('Required'));
    $required.append($requiredWrap);
    $grid.append($required);

    // Unique switch
    var $unique = el('div', 'field-control fc-unique');
    var $uniqueWrap = el('div', 'field-switch form-check form-switch');
    var $uniqueInput = el('input', 'form-check-input').attr('type', 'checkbox').attr('role', 'switch')
        .attr('id', controlId('unique', index)).attr('data-prop', 'unique')
        .prop('checked', !!field.unique && type !== 'jsonb');
    if (locked || type === 'jsonb') {
        $uniqueInput.prop('disabled', true);
    }
    $uniqueWrap.append($uniqueInput);
    $uniqueWrap.append(el('label', 'form-check-label').attr('for', controlId('unique', index)).text('Unique'));
    $unique.append($uniqueWrap);
    $grid.append($unique);

    // Max length
    var $maxLength = el('div', 'field-control fc-maxLength' + (studioFieldVisible(type, 'maxLength') ? '' : ' is-hidden'));
    $maxLength.append(el('label', 'mini-label').attr('for', controlId('maxLength', index)).text('Max length'));
    var $maxInput = el('input', 'form-control form-control-sm').attr('type', 'number')
        .attr('id', controlId('maxLength', index)).attr('data-prop', 'maxLength')
        .attr('min', '1').attr('max', '10000')
        .attr('placeholder', type === 'string' ? '255 if blank' : 'Optional').val(field.maxLength);
    if (locked) {
        $maxInput.prop('disabled', true);
    }
    $maxLength.append($maxInput);
    $grid.append($maxLength);

    // Relation module
    var $relation = el('div', 'field-control fc-relationModule' + (studioFieldVisible(type, 'relationModule') ? '' : ' is-hidden'));
    $relation.append(el('label', 'mini-label').attr('for', controlId('relationModule', index)).text('Relation module'));
    var $relationInput = el('input', 'form-control form-control-sm').attr('type', 'text')
        .attr('id', controlId('relationModule', index)).attr('data-prop', 'relationModule')
        .attr('list', 'studioModuleList').attr('placeholder', 'target_module')
        .attr('autocomplete', 'off').attr('spellcheck', 'false').attr('maxlength', '47').val(field.relationModule);
    if (locked) {
        $relationInput.prop('disabled', true);
    }
    $relation.append($relationInput);
    $grid.append($relation);

    // Relation display field (editable even on existing fields: stored in field settings)
    var $displayField = el('div', 'field-control fc-relationDisplayField' + (studioFieldVisible(type, 'relationDisplayField') ? '' : ' is-hidden'));
    $displayField.append(el('label', 'mini-label').attr('for', controlId('relationDisplayField', index)).text('Display field'));
    $displayField.append(el('input', 'form-control form-control-sm').attr('type', 'text')
        .attr('id', controlId('relationDisplayField', index)).attr('data-prop', 'relationDisplayField')
        .attr('placeholder', 'e.g. nama_vendor (optional)')
        .attr('autocomplete', 'off').attr('spellcheck', 'false').attr('maxlength', '51')
        .val(field.relationDisplayField || ''));
    $grid.append($displayField);

    // Options
    var $options = el('div', 'field-control fc-options' + (studioFieldVisible(type, 'options') ? '' : ' is-hidden'));
    $options.append(el('label', 'mini-label').attr('for', controlId('options', index)).text('Options'));
    $options.append(el('input', 'form-control form-control-sm').attr('type', 'text')
        .attr('id', controlId('options', index)).attr('data-prop', 'options')
        .attr('placeholder', 'draft, review, approved  or  draft=Draft, approved=Approved')
        .attr('autocomplete', 'off').val(field.options));
    $grid.append($options);

    // Default value
    var defaultValueVisible = studioFieldVisible(type, 'defaultValue');
    var $default = el('div', 'field-control fc-defaultValue' + (defaultValueVisible ? '' : ' is-hidden'));
    var defaultId = controlId('defaultValue', index);
    $default.append(el('label', 'mini-label').attr('for', defaultId).text('Default value'));
    var $defaultControl;
    if (type === 'boolean') {
        $defaultControl = el('select', 'form-select form-select-sm').attr('id', defaultId).attr('data-prop', 'defaultValue');
        $defaultControl.append(el('option').attr('value', '').text('No default'));
        $defaultControl.append(el('option').attr('value', 'true').text('true'));
        $defaultControl.append(el('option').attr('value', 'false').text('false'));
        $defaultControl.val(field.defaultValue === 'true' || field.defaultValue === 'false' ? field.defaultValue : '');
    } else if (type === 'jsonb') {
        $defaultControl = el('textarea', 'form-control form-control-sm').attr('id', defaultId).attr('data-prop', 'defaultValue')
            .attr('rows', 2).attr('placeholder', '{"files": []}').attr('spellcheck', 'false').val(field.defaultValue);
    } else if (type === 'integer') {
        $defaultControl = el('input', 'form-control form-control-sm').attr('type', 'number').attr('step', '1')
            .attr('id', defaultId).attr('data-prop', 'defaultValue').attr('placeholder', 'Optional').val(field.defaultValue);
    } else if (type === 'decimal') {
        $defaultControl = el('input', 'form-control form-control-sm').attr('type', 'number').attr('step', 'any')
            .attr('id', defaultId).attr('data-prop', 'defaultValue').attr('placeholder', 'Optional').val(field.defaultValue);
    } else if (type === 'date') {
        $defaultControl = el('input', 'form-control form-control-sm').attr('type', 'date')
            .attr('id', defaultId).attr('data-prop', 'defaultValue').val(field.defaultValue);
    } else if (type === 'datetime') {
        $defaultControl = el('input', 'form-control form-control-sm').attr('type', 'datetime-local')
            .attr('id', defaultId).attr('data-prop', 'defaultValue').val(field.defaultValue);
    } else {
        $defaultControl = el('input', 'form-control form-control-sm').attr('type', 'text')
            .attr('id', defaultId).attr('data-prop', 'defaultValue')
            .attr('placeholder', 'Optional').attr('autocomplete', 'off').val(field.defaultValue);
    }
    if (locked) {
        $defaultControl.prop('disabled', true);
    }
    $default.append($defaultControl);
    $grid.append($default);

    $card.append($grid);
    return $card;
}

export function applyStudioControlChange($control) {
    var studio = state.studio;
    if (!studio) {
        return;
    }
    var $card = $control.closest('.field-card');
    var index = parseInt($card.attr('data-index'), 10);
    var field = studio.fields[index];
    if (!field) {
        return;
    }
    var prop = $control.attr('data-prop');
    var isCheckbox = $control.attr('type') === 'checkbox';
    field[prop] = isCheckbox ? $control.prop('checked') : $control.val();

    if (prop === 'type') {
        if (field.type === 'jsonb') {
            field.unique = false;
        }
        if (field.type === 'relation') {
            field.options = '';
        } else {
            field.relationDisplayField = '';
        }
        if (field.type === 'file' || field.type === 'image') {
            field.options = '';
        }
        if (field.type !== 'string' && field.type !== 'text') {
            field.maxLength = '';
        }
        // Defaults are type-specific; reset so a stale value never becomes an invalid literal.
        field.defaultValue = '';
        renderStudioFields();
    }
    updateStudioPreview();
}

export function applyStudioTransitionChange($control) {
    var studio = state.studio;
    if (!studio || !studio.workflow) {
        return;
    }
    var index = parseInt($control.closest('.wf-transition-row').attr('data-index'), 10);
    var transition = studio.workflow.transitions[index];
    if (!transition) {
        return;
    }
    var prop = $control.attr('data-wf-prop');
    if ($control.attr('type') === 'checkbox') {
        transition[prop] = $control.prop('checked');
    } else {
        transition[prop] = String($control.val() || '');
    }
    updateStudioPreview();
}

export function parseOptionLiteral(raw, type) {
    if (type === 'integer' && /^-?\d+$/.test(raw)) {
        var intValue = parseInt(raw, 10);
        if (intValue >= -2147483648 && intValue <= 2147483647) {
            return intValue;
        }
    }
    if (type === 'decimal' && /^-?\d+(\.\d+)?$/.test(raw)) {
        return Number(raw);
    }
    if (type === 'boolean' && (raw === 'true' || raw === 'false')) {
        return raw === 'true';
    }
    return raw;
}

export function buildStudioBlueprint() {
    var studio = state.studio;
    var errors = [];
    var moduleName = String(studio.moduleName || '').trim();
    var label = String(studio.label || '').trim();

    if (!MODULE_NAME_RE.test(moduleName)) {
        errors.push('Module name must be 2–47 characters: lowercase letters, digits and underscores, starting with a letter.');
    }
    if (!label) {
        errors.push('Display label is required.');
    } else if (label.length > 160) {
        errors.push('Display label must be at most 160 characters.');
    }
    if (!studio.fields.length) {
        errors.push('Add at least one field.');
    }

    var seenNames = {};
    var fields = [];
    studio.fields.forEach(function (field, index) {
        var position = 'Field ' + (index + 1);
        var name = String(field.name || '').trim();
        var fieldLabel = String(field.label || '').trim();
        var type = FIELD_TYPES.indexOf(field.type) >= 0 ? field.type : 'string';
        var fieldValid = true;

        if (!FIELD_NAME_RE.test(name)) {
            errors.push(position + ': name must be lowercase letters, digits and underscores (2–51 characters, starting with a letter).');
            fieldValid = false;
        } else if (RESERVED_FIELD_NAMES.indexOf(name) >= 0) {
            errors.push(position + ': "' + name + '" is reserved for an audit or workflow column.');
            fieldValid = false;
        } else if (seenNames[name]) {
            errors.push(position + ': duplicate field name "' + name + '".');
            fieldValid = false;
        }
        seenNames[name] = true;

        if (!fieldLabel) {
            errors.push(position + ': label is required.');
            fieldValid = false;
        } else if (fieldLabel.length > 160) {
            errors.push(position + ': label must be at most 160 characters.');
            fieldValid = false;
        }

        var definition = {
            name: name,
            label: fieldLabel,
            type: type,
            required: !!field.required,
            unique: type === 'jsonb' ? false : !!field.unique
        };

        if (type === 'string' || type === 'text') {
            var maxText = String(field.maxLength === null || field.maxLength === undefined ? '' : field.maxLength).trim();
            if (maxText !== '') {
                var maxNumber = Number(maxText);
                if (!/^\d+$/.test(maxText) || maxNumber < 1 || maxNumber > 10000) {
                    errors.push(position + ': max length must be a whole number between 1 and 10000.');
                    fieldValid = false;
                } else {
                    definition.maxLength = maxNumber;
                }
            }
        }

        if (type === 'relation') {
            var relation = String(field.relationModule || '').trim();
            if (!MODULE_NAME_RE.test(relation)) {
                errors.push(position + ': relation module must be a valid module name.');
                fieldValid = false;
            } else {
                definition.relationModule = relation;
            }
            var displayField = String(field.relationDisplayField || '').trim();
            if (displayField !== '') {
                if (!FIELD_NAME_RE.test(displayField)) {
                    errors.push(position + ': relation display field must be a valid field name.');
                    fieldValid = false;
                } else {
                    definition.relationDisplayField = displayField;
                }
            }
        } else {
            var optionText = String(field.options || '').trim();
            if (optionText !== '' && type !== 'jsonb' && type !== 'file' && type !== 'image') {
                if (optionText.charAt(0) === '[') {
                    try {
                        var parsedOptions = JSON.parse(optionText);
                        if (!Array.isArray(parsedOptions)) {
                            errors.push(position + ': options JSON must be an array.');
                            fieldValid = false;
                        } else if (parsedOptions.length) {
                            definition.options = parsedOptions;
                        }
                    } catch (ignored) {
                        errors.push(position + ': options JSON is not valid JSON.');
                        fieldValid = false;
                    }
                } else {
                    var options = optionText.split(',').map(function (item) {
                        return item.trim();
                    }).filter(function (item) {
                        return item.length > 0;
                    }).map(function (item) {
                        var eq = item.indexOf('=');
                        if (eq > 0) {
                            return {
                                value: parseOptionLiteral(item.slice(0, eq).trim(), type),
                                label: item.slice(eq + 1).trim()
                            };
                        }
                        return parseOptionLiteral(item, type);
                    });
                    if (options.length) {
                        definition.options = options;
                    }
                }
            }
        }

        if (type !== 'relation' && type !== 'file' && type !== 'image') {
            var rawDefault = field.defaultValue;
            var defText = rawDefault === null || rawDefault === undefined ? '' : String(rawDefault).trim();
            if (type === 'boolean') {
                if (defText === 'true') {
                    definition.defaultValue = true;
                } else if (defText === 'false') {
                    definition.defaultValue = false;
                } else if (defText !== '') {
                    errors.push(position + ': default value for a boolean must be true or false.');
                    fieldValid = false;
                }
            } else if (defText !== '') {
                if (type === 'string' || type === 'text') {
                    definition.defaultValue = String(rawDefault);
                    if (definition.maxLength && definition.defaultValue.length > definition.maxLength) {
                        errors.push(position + ': default value is longer than the max length.');
                        fieldValid = false;
                    }
                } else if (type === 'integer') {
                    if (!/^-?\d+$/.test(defText) || Number(defText) < -2147483648 || Number(defText) > 2147483647) {
                        errors.push(position + ': default value must be a whole number.');
                        fieldValid = false;
                    } else {
                        definition.defaultValue = parseInt(defText, 10);
                    }
                } else if (type === 'decimal') {
                    if (!/^-?\d+(\.\d+)?$/.test(defText)) {
                        errors.push(position + ': default value must be a number such as 0 or 12.5.');
                        fieldValid = false;
                    } else {
                        definition.defaultValue = Number(defText);
                    }
                } else if (type === 'date') {
                    if (!/^\d{4}-\d{2}-\d{2}$/.test(defText)) {
                        errors.push(position + ': default value must be a date such as 2026-12-16.');
                        fieldValid = false;
                    } else {
                        definition.defaultValue = defText;
                    }
                } else if (type === 'datetime') {
                    if (!/^\d{4}-\d{2}-\d{2}[T ]\d{2}:\d{2}/.test(defText)) {
                        errors.push(position + ': default value must be a date and time.');
                        fieldValid = false;
                    } else {
                        definition.defaultValue = defText.replace(' ', 'T');
                    }
                } else if (type === 'jsonb') {
                    try {
                        definition.defaultValue = JSON.parse(defText);
                    } catch (ignored) {
                        errors.push(position + ': default value must be valid JSON.');
                        fieldValid = false;
                    }
                }
            }
        }

        if (!fieldValid) {
            $cardMarkInvalid(index);
        }
        fields.push(definition);
    });

    var blueprint = {
        moduleName: moduleName,
        label: label,
        softDelete: !!studio.softDelete,
        fields: fields
    };

    var workflow = studio.workflow;
    if (workflow && workflow.enabled) {
        var initialStatus = String(workflow.initialStatus || '').trim() || DEFAULT_WORKFLOW_STATUS;
        if (!WORKFLOW_STATE_RE.test(initialStatus)) {
            errors.push('Workflow: initial status must be uppercase letters, digits or underscores, starting with a letter (max 50 characters).');
        }
        var transitionsInput = Array.isArray(workflow.transitions) ? workflow.transitions : [];
        if (!transitionsInput.length) {
            errors.push('Workflow: add at least one transition.');
        } else if (transitionsInput.length > MAX_WORKFLOW_TRANSITIONS) {
            errors.push('Workflow: at most ' + MAX_WORKFLOW_TRANSITIONS + ' transitions are allowed.');
        }
        var seenActions = {};
        var transitions = [];
        transitionsInput.forEach(function (item, index) {
            var prefix = 'Workflow transition ' + (index + 1) + ': ';
            var action = String(item.action || '').trim();
            var transitionLabel = String(item.label || '').trim();
            var from = String(item.from || '').trim();
            var to = String(item.to || '').trim();
            var roles = String(item.allowedRoles || '').split(',').map(function (role) {
                return role.trim();
            }).filter(function (role) {
                return role.length > 0;
            });
            var uniqueRoles = [];
            roles.forEach(function (role) {
                if (uniqueRoles.indexOf(role) < 0) {
                    uniqueRoles.push(role);
                }
            });
            var transitionValid = true;
            if (!WORKFLOW_STATE_RE.test(action)) {
                errors.push(prefix + 'action must be uppercase letters, digits or underscores, starting with a letter (max 50 characters).');
                transitionValid = false;
            } else if (seenActions[action]) {
                errors.push(prefix + 'duplicate action "' + action + '".');
                transitionValid = false;
            }
            if (action) {
                seenActions[action] = true;
            }
            if (!transitionLabel) {
                errors.push(prefix + 'label is required.');
                transitionValid = false;
            } else if (transitionLabel.length > 160) {
                errors.push(prefix + 'label must be at most 160 characters.');
                transitionValid = false;
            }
            if (!WORKFLOW_STATE_RE.test(from)) {
                errors.push(prefix + 'from status must be uppercase letters, digits or underscores (max 50 characters).');
                transitionValid = false;
            }
            if (!WORKFLOW_STATE_RE.test(to)) {
                errors.push(prefix + 'to status must be uppercase letters, digits or underscores (max 50 characters).');
                transitionValid = false;
            }
            if (WORKFLOW_STATE_RE.test(from) && WORKFLOW_STATE_RE.test(to) && from === to) {
                errors.push(prefix + 'from and to statuses must be different.');
                transitionValid = false;
            }
            if (!uniqueRoles.length) {
                errors.push(prefix + 'allowed roles are required (comma-separated role codes).');
                transitionValid = false;
            } else {
                uniqueRoles.forEach(function (role) {
                    if (!ROLE_CODE_RE.test(role)) {
                        errors.push(prefix + 'role code "' + role + '" is not valid (letters, digits and underscores, max 64 characters).');
                        transitionValid = false;
                    }
                });
            }
            var notifyRoles = uniqueList(String(item.notifyRoles || '').split(','));
            if (notifyRoles.length > 20) {
                errors.push(prefix + 'notify roles: at most 20 role codes are allowed.');
                transitionValid = false;
            }
            notifyRoles.forEach(function (role) {
                if (!ROLE_CODE_RE.test(role)) {
                    errors.push(prefix + 'notify role code "' + role + '" is not valid (letters, digits and underscores, max 64 characters).');
                    transitionValid = false;
                }
            });
            var webhookUrl = String(item.webhookUrl || '').trim();
            if (webhookUrl) {
                var webhookProblem = transitionWebhookProblem(webhookUrl);
                if (webhookProblem) {
                    errors.push(prefix + webhookProblem);
                    transitionValid = false;
                }
            }
            if (!transitionValid) {
                $('#studioTransitions .wf-transition-row[data-index="' + index + '"]').addClass('is-bad');
            }
            var definition = {
                action: action,
                label: transitionLabel,
                from: from,
                to: to,
                allowedRoles: uniqueRoles,
                requireRemarks: !!item.requireRemarks
            };
            if (notifyRoles.length || webhookUrl) {
                definition.notifications = {
                    notifyRoles: notifyRoles,
                    webhookUrl: webhookUrl || null
                };
            }
            transitions.push(definition);
        });
        blueprint.workflow = {
            initialStatus: initialStatus,
            transitions: transitions
        };
    }

    return {
        blueprint: blueprint,
        errors: errors
    };
}

export function $cardMarkInvalid(index) {
    $('#studioFields .field-card[data-index="' + index + '"]').addClass('is-bad');
}

export function updateStudioPreview() {
    var studio = state.studio;
    if (!studio) {
        return;
    }
    $('#studioFields .field-card').removeClass('is-bad');
    $('#studioTransitions .wf-transition-row').removeClass('is-bad');
    var built = buildStudioBlueprint();
    $('#studioPreview').text(JSON.stringify(built.blueprint, null, 2));
    var $hint = $('#studioBuildHint');
    if (built.errors.length) {
        $hint.removeClass('d-none').text(built.errors.length + ' issue' + (built.errors.length === 1 ? '' : 's')
            + ' to fix before deploy — ' + built.errors[0]);
    } else {
        $hint.addClass('d-none').text('');
    }
}

export function deployStudioBlueprint() {
    if (!isSuperAdmin()) {
        showStudioFeedback('danger', 'Only SUPER_ADMIN users can change schemas.', []);
        return;
    }
    var built = buildStudioBlueprint();
    if (built.errors.length) {
        showStudioFeedback('danger', 'Fix these issues before deploying:', built.errors);
        updateStudioPreview();
        return;
    }
    clearStudioFeedback();
    var $btn = $('#studioDeployBtn').prop('disabled', true).text('Deploying…');
    var updating = state.studio.isUpdate;

    apiAjax({
        url: '/api/sys/modules',
        method: 'POST',
        contentType: 'application/json',
        data: JSON.stringify(built.blueprint)
    }).done(function (saved, textStatus, xhr) {
        var created = xhr.status === 201 || (!updating && xhr.status !== 200);
        var message = (created ? 'Created' : 'Updated') + ' module “' + (saved.label || saved.moduleName)
            + '” — table ' + saved.tableName + ' is live with ' + (saved.fields ? saved.fields.length : 0) + ' field' + ((saved.fields && saved.fields.length === 1) ? '' : 's') + '.';
        if (saved.workflow && saved.workflow.enabled) {
            var workflowCount = Array.isArray(saved.workflow.transitions) ? saved.workflow.transitions.length : 0;
            message += ' Approval workflow enabled (' + workflowCount + ' transition' + (workflowCount === 1 ? '' : 's') + ').';
        }
        loadModules(true);
        loadStudioFromSchema(saved, true);
        showStudioFeedback('success', message, []);
        showToast('Module “' + (saved.label || saved.moduleName) + '” deployed');
    }).fail(function (xhr) {
        var problem = problemFromXhr(xhr);
        showStudioFeedback('danger', problem.title, problem.messages);
    }).always(function () {
        $btn.prop('disabled', false).text('Deploy live');
    });
}

/* ---------------------------------------------------------------------
 * AI App Generator modal
 * ------------------------------------------------------------------- */
export function openAiModal() {
    if (!isSuperAdmin()) {
        showToast('The AI App Generator is only available to SUPER_ADMIN users.', true);
        return;
    }
    $('#aiAlert').addClass('d-none').empty();
    $('#aiGenerateBtn').prop('disabled', false).html('<span aria-hidden="true">✦</span> Generate blueprint');
    modalFor(document.getElementById('aiModal')).show();
}

export function generateBlueprintFromPrompt() {
    var prompt = String($('#aiPrompt').val() || '').trim();
    var $alert = $('#aiAlert');
    if (!prompt) {
        fillAlert($alert, 'Describe the app you want to create first.', []);
        return;
    }
    $alert.addClass('d-none').empty();
    var $btn = $('#aiGenerateBtn').prop('disabled', true).text('Generating…');
    apiAjax({
        url: '/api/sys/ai-generate',
        method: 'POST',
        contentType: 'application/json',
        data: JSON.stringify({ prompt: prompt }),
        // Model replies can be slow (especially local Ollama); the server read timeout is 180s.
        timeout: 190000
    }).done(function (response) {
        var blueprint = response && response.blueprint ? response.blueprint : response;
        if (!blueprint || typeof blueprint !== 'object' || !Array.isArray(blueprint.fields)) {
            fillAlert($alert, 'The generator returned an unexpected response.', []);
            return;
        }
        modalFor(document.getElementById('aiModal')).hide();
        loadBlueprintIntoStudio(blueprint);
        navigate('#/studio');
        var summary = response && response.summary ? response.summary : 'Draft blueprint loaded into App Studio.';
        var simulated = !response || response.simulated !== false;
        var modelName = response && response.model ? String(response.model) : '';
        showStudioFeedback('info', summary, simulated
            ? ['Simulated local draft — no external AI model was called. Review every field, then deploy.']
            : ['Generated by ' + (modelName ? 'model “' + modelName + '”' : 'the configured AI model')
                + '. Review every field before deploying.']);
        showToast('Draft blueprint loaded into App Studio');
    }).fail(function (xhr) {
        var problem = problemFromXhr(xhr);
        fillAlert($alert, problem.title, problem.messages);
    }).always(function () {
        $btn.prop('disabled', false).html('<span aria-hidden="true">✦</span> Generate blueprint');
    });
}

export function loadBlueprintIntoStudio(blueprint) {
    var module = {
        moduleName: blueprint.moduleName || '',
        label: blueprint.label || '',
        softDelete: blueprint.softDelete !== false,
        fields: Array.isArray(blueprint.fields) ? blueprint.fields : [],
        workflow: blueprint.workflow && typeof blueprint.workflow === 'object' ? blueprint.workflow : null
    };
    loadStudioFromSchema(module, false);
    state.studio.nameTouched = true;
}

/* ---------------------------------------------------------------------
 * Blueprint bundle export / import
 * ------------------------------------------------------------------- */
export function exportBlueprintBundle() {
    if (!isSuperAdmin()) {
        showToast('Only SUPER_ADMIN users can export blueprints.', true);
        return;
    }
    var token = getToken();
    if (!token) {
        handleUnauthorized();
        return;
    }
    var $btn = $('#studioExportBlueprintsBtn').prop('disabled', true).text('Exporting…');
    clearStudioFeedback();
    fetch('/api/sys/export-blueprints', {
        method: 'GET',
        headers: {
            'Authorization': 'Bearer ' + token,
            'Cache-Control': 'no-cache',
            'Pragma': 'no-cache'
        }
    }).then(function (response) {
        if (response.status === 401) {
            handleUnauthorized();
            return null;
        }
        if (!response.ok) {
            return response.text().then(function (text) {
                var payload = null;
                try {
                    payload = text ? JSON.parse(text) : null;
                } catch (ignored) {
                    payload = null;
                }
                var problem = problemFromXhr({ status: response.status, responseJSON: payload });
                showStudioFeedback('danger', problem.title || 'Export failed', problem.messages);
                return null;
            });
        }
        var filename = 'blueprints.json';
        var disposition = response.headers.get('Content-Disposition') || '';
        var match = /filename\*?=(?:UTF-8'')?"?([^";]+)"?/i.exec(disposition);
        if (match && match[1]) {
            try {
                filename = decodeURIComponent(match[1].replace(/"/g, ''));
            } catch (ignored) {
                filename = match[1].replace(/"/g, '');
            }
        }
        var countHeader = response.headers.get('X-Blueprint-Module-Count');
        return response.blob().then(function (blob) {
            var downloadUrl = window.URL.createObjectURL(blob);
            var link = document.createElement('a');
            link.href = downloadUrl;
            link.download = filename;
            link.style.display = 'none';
            document.body.appendChild(link);
            link.click();
            document.body.removeChild(link);
            window.setTimeout(function () {
                window.URL.revokeObjectURL(downloadUrl);
            }, 1000);
            var count = countHeader === null || countHeader === '' ? NaN : parseInt(countHeader, 10);
            showToast(isNaN(count)
                ? 'Blueprint bundle download started (' + filename + ')'
                : 'Exported ' + count + ' module blueprint' + (count === 1 ? '' : 's') + ' to ' + filename);
        });
    }).catch(function () {
        if (state.auth.user) {
            showStudioFeedback('danger', 'Export failed',
                ['Network error — the blueprint bundle could not be downloaded.']);
        }
    }).then(function () {
        $('#studioExportBlueprintsBtn').prop('disabled', false).text('Export All Blueprints');
    });
}

export function resetBlueprintImportForm() {
    if ($('#blueprintImportFile')[0]) {
        $('#blueprintImportFile')[0].value = '';
    }
    $('#blueprintImportText').val('');
    $('#blueprintImportAlert').addClass('d-none').empty().removeClass('alert-danger alert-success alert-info alert-warning');
    $('#blueprintImportHint').text('Choosing a file fills this box so you can review the bundle before importing.');
    $('#blueprintImportSubmitBtn').prop('disabled', false).text('Import blueprints');
}

export function openBlueprintImportModal() {
    if (!isSuperAdmin()) {
        showToast('Only SUPER_ADMIN users can import blueprints.', true);
        return;
    }
    resetBlueprintImportForm();
    modalFor(document.getElementById('blueprintImportModal')).show();
    $('#blueprintImportModal').one('shown.bs.modal', function () {
        $('#blueprintImportText').trigger('focus');
    });
}

export function loadBlueprintImportFile() {
    var input = document.getElementById('blueprintImportFile');
    var file = input && input.files && input.files[0] ? input.files[0] : null;
    if (!file) {
        return;
    }
    var $alert = $('#blueprintImportAlert');
    $alert.addClass('d-none').empty();
    if (file.size > 10 * 1024 * 1024) {
        fillAlert($alert, 'The bundle file is larger than 10 MB.', []);
        input.value = '';
        return;
    }
    var reader = new FileReader();
    reader.onload = function () {
        $('#blueprintImportText').val(String(reader.result || ''));
        $('#blueprintImportHint').text('Loaded ' + file.name + ' (' + formatNumber(file.size)
            + ' bytes). Review the JSON, then import.');
    };
    reader.onerror = function () {
        fillAlert($alert, 'The selected file could not be read.', []);
    };
    reader.readAsText(file);
}

export function submitBlueprintImport() {
    var $alert = $('#blueprintImportAlert');
    $alert.addClass('d-none').empty();
    if (!isSuperAdmin()) {
        fillAlert($alert, 'Only SUPER_ADMIN users can import blueprints.', []);
        return;
    }
    var text = String($('#blueprintImportText').val() || '').trim();
    if (!text) {
        fillAlert($alert, 'Choose a bundle file or paste the bundle JSON first.', []);
        $('#blueprintImportText').trigger('focus');
        return;
    }
    var payload;
    try {
        payload = JSON.parse(text);
    } catch (ignored) {
        fillAlert($alert, 'The bundle is not valid JSON.',
            ['Check the file contents — it should be the JSON downloaded from Export All Blueprints.']);
        return;
    }
    if (!payload || typeof payload !== 'object' || Array.isArray(payload)) {
        fillAlert($alert, 'The bundle must be a JSON object.',
            ['Expected {"format":"nocode-blueprint-bundle","version":1,"modules":[...]}.']);
        return;
    }
    var $btn = $('#blueprintImportSubmitBtn').prop('disabled', true).text('Importing…');
    apiAjax({
        url: '/api/sys/import-blueprints',
        method: 'POST',
        contentType: 'application/json',
        data: text,
        timeout: 120000
    }).done(function (result) {
        var imported = result && typeof result.imported === 'number' ? result.imported : 0;
        var created = result && typeof result.created === 'number' ? result.created : 0;
        var updated = result && typeof result.updated === 'number' ? result.updated : 0;
        var modules = result && Array.isArray(result.modules) ? result.modules : [];
        var summary = 'Imported ' + imported + ' module blueprint' + (imported === 1 ? '' : 's')
            + ' — ' + created + ' created, ' + updated + ' updated.';
        modalFor(document.getElementById('blueprintImportModal')).hide();
        loadModules(true);
        clearStudioFeedback();
        showStudioFeedback('success', summary, modules.map(function (item) {
            return item.moduleName + ' (' + item.action + ', ' + item.fieldCount + ' field'
                + (item.fieldCount === 1 ? '' : 's') + ') → ' + item.tableName;
        }));
        showToast('Blueprint import complete: ' + imported + ' module' + (imported === 1 ? '' : 's'));
    }).fail(function (xhr) {
        var problem = problemFromXhr(xhr);
        fillAlert($alert, problem.title || 'Import failed', problem.messages);
    }).always(function () {
        $btn.prop('disabled', false).text('Import blueprints');
    });
}
