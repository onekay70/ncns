/* Audit history modal and workflow transition modal. */

import { $, el, formatDateTime, modalFor, state } from './core.js';
import { can, findWorkflowTransition, workflowStatusLabel } from './auth.js';
import { apiAjax, fillAlert, problemFromXhr, showToast } from './api.js';
import { findRow, loadDataList, loadModules, recordSummary } from './datatable.js';

/* ---------------------------------------------------------------------
 * Audit history modal
 * ------------------------------------------------------------------- */
export function auditFieldLabel(module, key) {
    var known = {
        id: 'ID',
        created_at: 'Created at',
        updated_at: 'Updated at',
        deleted_at: 'Deleted at',
        workflow_status: 'Workflow status',
        workflow_remarks: 'Workflow remarks',
        action: 'Action',
        transitionLabel: 'Transition',
        fromStatus: 'From status',
        toStatus: 'To status',
        remarks: 'Remarks',
        performedBy: 'Performed by',
        occurredAt: 'Occurred at',
        email: 'Email delivery',
        webhook: 'Webhook delivery'
    };
    if (known[key]) {
        return known[key];
    }
    var fields = module && module.fields ? module.fields : [];
    for (var i = 0; i < fields.length; i++) {
        if (fields[i].name === key) {
            return fields[i].label || key;
        }
    }
    return key;
}

export function auditValueText(value) {
    if (value === null || value === undefined) {
        return '—';
    }
    if (typeof value === 'boolean') {
        return value ? 'Yes' : 'No';
    }
    if (typeof value === 'object') {
        try {
            return JSON.stringify(value);
        } catch (ignored) {
            return String(value);
        }
    }
    var text = String(value);
    if (text === '') {
        return '—';
    }
    if (/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}/.test(text)) {
        return formatDateTime(text);
    }
    return text;
}

export function sameAuditValue(a, b) {
    if (a === b) {
        return true;
    }
    if ((a === null || a === undefined) && (b === null || b === undefined)) {
        return true;
    }
    if (typeof a === 'object' || typeof b === 'object') {
        try {
            return JSON.stringify(a === undefined ? null : a) === JSON.stringify(b === undefined ? null : b);
        } catch (ignored) {
            return false;
        }
    }
    return false;
}

export function buildAuditDiff(module, entry) {
    var oldData = entry.oldData && typeof entry.oldData === 'object' && !Array.isArray(entry.oldData)
        ? entry.oldData : null;
    var newData = entry.newData && typeof entry.newData === 'object' && !Array.isArray(entry.newData)
        ? entry.newData : null;
    var keys = [];
    function addKeys(source) {
        if (!source) {
            return;
        }
        Object.keys(source).forEach(function (key) {
            if (keys.indexOf(key) < 0) {
                keys.push(key);
            }
        });
    }
    addKeys(oldData);
    addKeys(newData);
    var showAll = entry.action === 'CREATE' || entry.action === 'DELETE';
    var changedKeys = keys.filter(function (key) {
        var oldValue = oldData ? oldData[key] : undefined;
        var newValue = newData ? newData[key] : undefined;
        return showAll || !sameAuditValue(oldValue, newValue);
    });
    if (!changedKeys.length) {
        return el('p', 'audit-note').text('No field values changed.');
    }
    var $wrap = el('div', 'audit-diff-wrap');
    var $table = el('table', 'audit-diff');
    var $thead = el('thead');
    var $headRow = el('tr');
    $headRow.append(el('th', 'audit-field').text('Field'));
    $headRow.append(el('th').text('Old value'));
    $headRow.append(el('th').text('New value'));
    $thead.append($headRow);
    $table.append($thead);
    var $tbody = el('tbody');
    changedKeys.forEach(function (key) {
        var oldHas = !!(oldData && Object.prototype.hasOwnProperty.call(oldData, key));
        var newHas = !!(newData && Object.prototype.hasOwnProperty.call(newData, key));
        var oldValue = oldHas ? oldData[key] : undefined;
        var newValue = newHas ? newData[key] : undefined;
        var changed = !sameAuditValue(oldValue, newValue);
        var $row = el('tr');
        $row.append(el('td', 'audit-field').text(auditFieldLabel(module, key)).attr('title', key));
        var $oldCell = el('td', 'audit-old' + (changed && oldHas ? ' is-changed' : ''));
        $oldCell.text(oldHas ? auditValueText(oldValue) : '—');
        $row.append($oldCell);
        var $newCell = el('td', 'audit-new' + (changed && newHas ? ' is-changed' : ''));
        $newCell.text(newHas ? auditValueText(newValue) : '—');
        $row.append($newCell);
        $tbody.append($row);
    });
    $table.append($tbody);
    $wrap.append($table);
    return $wrap;
}

/**
 * Human-readable one-line summary of a NOTIFICATION delivery audit entry, built only
 * from the structured newData payload written by the server (never raw HTML).
 */
export function notificationAuditNote(entry) {
    var data = entry && entry.newData && typeof entry.newData === 'object' && !Array.isArray(entry.newData)
        ? entry.newData : null;
    if (!data) {
        return 'Notification: delivery recorded';
    }
    var transition = String(data.transitionLabel || data.action || 'transition');
    var parts = [];
    if (data.fromStatus || data.toStatus) {
        parts.push(transition + ' (' + String(data.action || '') + ') · '
            + workflowStatusLabel(data.fromStatus) + ' → ' + workflowStatusLabel(data.toStatus));
    } else {
        parts.push(transition);
    }
    var email = data.email && typeof data.email === 'object' ? data.email : null;
    if (email) {
        var emailStatus = String(email.status || 'UNKNOWN');
        var recipientCount = Number(email.recipientCount) || 0;
        if (emailStatus === 'SENT') {
            parts.push('Email sent to ' + recipientCount + (recipientCount === 1 ? ' recipient' : ' recipients'));
        } else if (emailStatus === 'SKIPPED') {
            parts.push('Email skipped' + (email.reason ? ' (' + String(email.reason) + ')' : ''));
        } else if (emailStatus === 'FAILED') {
            parts.push('Email failed' + (email.error ? ': ' + String(email.error) : ''));
        } else {
            parts.push('Email ' + emailStatus.toLowerCase());
        }
    }
    var webhook = data.webhook && typeof data.webhook === 'object' ? data.webhook : null;
    if (webhook) {
        var webhookStatus = String(webhook.status || 'UNKNOWN');
        var target = webhook.target ? ' ' + String(webhook.target) : '';
        if (webhookStatus === 'DELIVERED') {
            parts.push('Webhook delivered to' + target
                + (webhook.httpStatus ? ' (HTTP ' + webhook.httpStatus + ')' : ''));
        } else if (webhookStatus === 'FAILED') {
            parts.push('Webhook failed' + (webhook.error ? ': ' + String(webhook.error) : '')
                + (target ? ' (' + String(webhook.target) + ')' : ''));
        } else {
            parts.push('Webhook ' + webhookStatus.toLowerCase() + target);
        }
    }
    return 'Notification: ' + parts.join(' · ');
}

export function buildAuditEntry(module, entry) {
    var $entry = el('article', 'audit-entry');
    var $head = el('div', 'audit-entry-head');
    var action = String(entry.action || 'UPDATE').toLowerCase();
    var actionClass = action === 'create' ? 'is-create'
        : action === 'update' ? 'is-update'
        : action === 'delete' ? 'is-delete'
        : action === 'workflow_transition' ? 'is-workflow-transition'
        : action === 'notification' ? 'is-notification' : 'is-update';
    $head.append(el('span', 'audit-badge ' + actionClass)
        .text(String(entry.action || 'UNKNOWN').replace(/_/g, ' ')));
    $head.append(el('span', 'audit-time').text(formatDateTime(entry.createdAt)));
    $entry.append($head);

    var $meta = el('div', 'audit-meta');
    $meta.append(el('span').text('By ' + (entry.performedBy || 'system')));
    if (entry.ipAddress) {
        $meta.append(el('span').text('IP ' + entry.ipAddress));
    }
    if (entry.id !== undefined && entry.id !== null) {
        $meta.append(el('span').text('Entry #' + entry.id));
    }
    $entry.append($meta);

    if (entry.action === 'WORKFLOW_TRANSITION') {
        var oldData = entry.oldData && typeof entry.oldData === 'object' ? entry.oldData : null;
        var newData = entry.newData && typeof entry.newData === 'object' ? entry.newData : null;
        var fromStatus = oldData ? oldData.workflow_status : null;
        var toStatus = newData ? newData.workflow_status : null;
        if (toStatus) {
            var transition = findWorkflowTransition(module, fromStatus, toStatus);
            var note = 'Workflow: ' + workflowStatusLabel(fromStatus) + ' → ' + workflowStatusLabel(toStatus);
            if (transition) {
                note = (transition.label || transition.action) + ' (' + transition.action + ') · ' + note;
            }
            $entry.append(el('p', 'audit-note').text(note));
        }
    } else if (entry.action === 'NOTIFICATION') {
        $entry.append(el('p', 'audit-note').text(notificationAuditNote(entry)));
    }

    $entry.append(buildAuditDiff(module, entry));
    return $entry;
}

export function openAuditModal(module, id) {
    if (!module || !can(module.moduleName, 'canRead')) {
        showToast('Your role cannot view audit history for this module.', true);
        return;
    }
    var row = findRow(id);
    var summary = recordSummary(module, row);
    state.audit = { moduleName: module.moduleName, id: id, seq: 0 };
    $('#auditModalTitle').text('Audit history');
    $('#auditModalSubtitle').text((module.label || module.moduleName) + ' · record #' + id
        + (summary && summary !== '#' + id ? ' · ' + summary : ''));
    var $alert = $('#auditAlert').addClass('d-none').empty();
    var $entries = $('#auditEntries').empty();
    $entries.append(el('div', 'audit-loading').text('Loading audit history…'));
    modalFor(document.getElementById('auditModal')).show();

    var request = state.audit;
    request.seq += 1;
    var seq = request.seq;
    apiAjax({
        url: '/api/sys/audit-logs',
        method: 'GET',
        data: { moduleName: module.moduleName, recordId: id, limit: 200 }
    }).done(function (list) {
        if (state.audit !== request || request.seq !== seq) {
            return;
        }
        var entries = Array.isArray(list) ? list : [];
        $entries.empty();
        if (!entries.length) {
            $entries.append(el('div', 'audit-empty').text('No audit history yet for this record.'));
            return;
        }
        entries.forEach(function (item) {
            $entries.append(buildAuditEntry(module, item));
        });
    }).fail(function (xhr) {
        if (state.audit !== request || request.seq !== seq) {
            return;
        }
        $entries.empty();
        var problem = problemFromXhr(xhr);
        fillAlert($alert, problem.title, problem.messages);
    });
}

/* ---------------------------------------------------------------------
 * Workflow transition modal
 * ------------------------------------------------------------------- */
export function openTransitionModal(module, row, transition) {
    if (!module || !row || !transition) {
        return;
    }
    state.pendingTransition = {
        moduleName: module.moduleName,
        id: row.id,
        action: transition.action,
        to: transition.to,
        requireRemarks: !!transition.requireRemarks
    };
    var label = transition.label || transition.action;
    $('#transitionModalTitle').text(label);
    $('#transitionModalText').text('Move record #' + row.id + ' from '
        + workflowStatusLabel(transition.from) + ' to ' + workflowStatusLabel(transition.to)
        + ' using action ' + transition.action + '.');
    $('#transitionAlert').addClass('d-none').empty();
    $('#transitionRemarksReq').toggleClass('d-none', !transition.requireRemarks);
    $('#transitionRemarks')
        .val('')
        .removeClass('is-invalid')
        .attr('placeholder', transition.requireRemarks
            ? 'Required — explain this decision'
            : 'Optional note for the audit trail');
    $('#transitionConfirmBtn').prop('disabled', false).text('Apply transition');
    modalFor(document.getElementById('transitionModal')).show();
    window.setTimeout(function () {
        $('#transitionRemarks').trigger('focus');
    }, 180);
}

export function confirmTransition() {
    var pending = state.pendingTransition;
    if (!pending) {
        return;
    }
    var module = state.modulesByName[pending.moduleName];
    if (!module) {
        return;
    }
    var remarks = String($('#transitionRemarks').val() || '').trim();
    var $alert = $('#transitionAlert');
    if (pending.requireRemarks && !remarks) {
        fillAlert($alert, 'Remarks required', ['This transition requires remarks explaining the decision.']);
        $('#transitionRemarks').addClass('is-invalid').trigger('focus');
        return;
    }
    $alert.addClass('d-none').empty();
    $('#transitionRemarks').removeClass('is-invalid');
    var $btn = $('#transitionConfirmBtn').prop('disabled', true).text('Applying…');
    apiAjax({
        url: '/api/data/' + encodeURIComponent(module.moduleName) + '/' + pending.id + '/transition',
        method: 'POST',
        contentType: 'application/json',
        data: JSON.stringify({ action: pending.action, remarks: remarks || null })
    }).done(function (updated) {
        modalFor(document.getElementById('transitionModal')).hide();
        state.pendingTransition = null;
        var statusText = updated && updated.workflow_status
            ? workflowStatusLabel(updated.workflow_status) : workflowStatusLabel(pending.to);
        showToast('Transitioned to ' + statusText);
        loadModules(true);
        loadDataList();
    }).fail(function (xhr) {
        var problem = problemFromXhr(xhr);
        fillAlert($alert, problem.title || 'Transition failed', problem.messages);
        if (problem.status === 409 || problem.status === 404) {
            loadDataList();
        }
    }).always(function () {
        $btn.prop('disabled', false).text('Apply transition');
    });
}
