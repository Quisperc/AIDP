/* ==========================================================================
   AIDP 管理台与认证页交互脚本（零依赖、离线可用、渐进增强）
   --------------------------------------------------------------------------
   - 密码显隐、复制芯片、提示条关闭、防重复提交、授权页拒绝回退
   - 浮窗 Modal、右侧详情抽屉 Drawer、自定义浮层 Popover、弹窗 Tabs
   - 用户/客户端新增编辑弹窗回填、统一确认弹窗、审计详情结构化抽屉
   - 快捷预设芯片（TTL / 宽限期）与 Escape / 遮罩关闭
   ========================================================================== */
(function () {
  'use strict';

  var EYE_OPEN =
    '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M12 5C6.5 5 2 9.2 1 12c1 2.8 5.5 7 11 7s10-4.2 11-7c-1-2.8-5.5-7-11-7zm0 11.5a4.5 4.5 0 1 1 0-9 4.5 4.5 0 0 1 0 9zm0-7a2.5 2.5 0 1 0 0 5 2.5 2.5 0 0 0 0-5z"/></svg>';
  var EYE_OFF =
    '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M3.3 2 2 3.3l3.1 3.1C3.1 8 1.6 10.1 1 12c1 2.8 5.5 7 11 7 2 0 3.8-.5 5.4-1.4l3.3 3.4 1.3-1.3L3.3 2zM12 16.5a4.5 4.5 0 0 1-4.5-4.5c0-.6.1-1.2.4-1.8l1.6 1.6a2.5 2.5 0 0 0 2.7 2.7l1.6 1.6c-.6.3-1.2.4-1.8.4zm0-11.5c5.5 0 10 4.2 11 7-.5 1.4-1.6 3.1-3.2 4.5l-2.6-2.6c.5-.6.8-1.2.8-1.9a4.5 4.5 0 0 0-4.5-4.5c-.7 0-1.3.3-1.9.8L9 5.7C9.9 5.2 10.9 5 12 5z"/></svg>';

  function syncBodyScroll() {
    var openOverlay = document.querySelector('.modal-backdrop.is-open, .drawer-backdrop.is-open');
    document.body.classList.toggle('has-modal', Boolean(openOverlay));
  }

  function closePopovers(except) {
    document.querySelectorAll('.popover.is-open').forEach(function (pop) {
      if (pop !== except) pop.classList.remove('is-open');
    });
    document.querySelectorAll('[data-popover-toggle]').forEach(function (toggle) {
      var targetId = toggle.getAttribute('data-popover-toggle');
      var target = targetId ? document.getElementById(targetId) : null;
      toggle.setAttribute('aria-expanded', String(Boolean(target && target === except && target.classList.contains('is-open'))));
    });
  }

  function openModal(id) {
    var el = document.getElementById(id);
    if (!el) return;
    closePopovers();
    el.classList.add('is-open');
    el.setAttribute('aria-hidden', 'false');
    syncBodyScroll();
    setTimeout(function () {
      var target = el.querySelector(
        'input:not([type="hidden"]):not([disabled]):not([readonly]), textarea:not([disabled])'
      );
      if (target && target.offsetParent !== null) target.focus({ preventScroll: true });
    }, 60);
  }

  function closeAllOverlays() {
    document.querySelectorAll('.modal-backdrop.is-open, .drawer-backdrop.is-open').forEach(function (el) {
      el.classList.remove('is-open');
      el.setAttribute('aria-hidden', 'true');
    });
    closePopovers();
    syncBodyScroll();
  }

  function switchTab(container, tabName) {
    if (!container) return;
    container.querySelectorAll('[data-tab-target]').forEach(function (btn) {
      var active = btn.getAttribute('data-tab-target') === tabName;
      btn.classList.toggle('is-active', active);
      btn.setAttribute('aria-selected', String(active));
    });
    container.querySelectorAll('[data-tab-panel]').forEach(function (panel) {
      panel.hidden = panel.getAttribute('data-tab-panel') !== tabName;
    });
  }

  function setRadio(form, name, val) {
    var radios = form.querySelectorAll('input[type="radio"][name="' + name + '"]');
    radios.forEach(function (r) {
      r.checked = r.value === String(val);
    });
  }

  function prepareUserModal(btn) {
    var modal = document.getElementById('userModal');
    var form = document.getElementById('userModalForm');
    if (!modal || !form) return;
    var mode = btn.getAttribute('data-user-modal');
    var titleEl = modal.querySelector('[data-modal-title]');
    var subEl = modal.querySelector('[data-modal-sub]');
    var submitEl = modal.querySelector('[data-modal-submit]');
    var createWrap = modal.querySelector('[data-mode-create]');
    var editWrap = modal.querySelector('[data-mode-edit]');
    var usernameInput = form.querySelector('input[name="username"]');
    var usernameStatic = modal.querySelector('[data-user-static-name]');
    var pwdLabel = modal.querySelector('[data-user-pwd-label]');
    var pwdInput = form.querySelector('input[name="password"]');
    var emailInput = form.querySelector('input[name="email"]');
    var nickInput = form.querySelector('input[name="nickname"]');
    var statusField = modal.querySelector('[data-user-status-field]');

    pwdInput.value = '';
    if (mode === 'edit') {
      var id = btn.getAttribute('data-id') || '';
      var username = btn.getAttribute('data-username') || '';
      form.setAttribute('action', '/admin/users/' + encodeURIComponent(id));
      titleEl.textContent = '编辑用户';
      subEl.textContent = '密码留空表示不修改；停用或降级会立即吊销在线会话。';
      submitEl.textContent = '保存修改';
      createWrap.hidden = true;
      editWrap.hidden = false;
      usernameInput.disabled = true;
      usernameInput.required = false;
      usernameStatic.textContent = username;
      pwdLabel.textContent = '重置密码（留空不修改）';
      pwdInput.required = false;
      pwdInput.placeholder = '留空则保持原密码';
      emailInput.value = btn.getAttribute('data-email') || '';
      nickInput.value = btn.getAttribute('data-nickname') || '';
      setRadio(form, 'role', btn.getAttribute('data-role') || 'ROLE_USER');
      setRadio(form, 'enabled', btn.getAttribute('data-enabled') || 'true');
      statusField.hidden = false;
    } else {
      form.setAttribute('action', '/admin/users');
      titleEl.textContent = '新增用户';
      subEl.textContent = '用户名创建后不可修改，交付初始密码后请提示对方改密。';
      submitEl.textContent = '创建用户';
      createWrap.hidden = false;
      editWrap.hidden = true;
      usernameInput.disabled = false;
      usernameInput.required = true;
      usernameInput.value = '';
      pwdLabel.textContent = '初始密码';
      pwdInput.required = true;
      pwdInput.placeholder = '至少 8 位，避免使用弱口令';
      emailInput.value = '';
      nickInput.value = '';
      setRadio(form, 'role', 'ROLE_USER');
      statusField.hidden = true;
    }
    openModal('userModal');
  }

  function prepareClientModal(btn) {
    var modal = document.getElementById('clientModal');
    var form = document.getElementById('clientModalForm');
    if (!modal || !form) return;
    var mode = btn.getAttribute('data-client-modal');
    var titleEl = modal.querySelector('[data-modal-title]');
    var subEl = modal.querySelector('[data-modal-sub]');
    var submitEl = modal.querySelector('[data-modal-submit]');
    var createWrap = modal.querySelector('[data-mode-create]');
    var editWrap = modal.querySelector('[data-mode-edit]');
    var idInput = form.querySelector('input[name="clientId"]');
    var idStatic = modal.querySelector('[data-client-static-id]');
    var secretLabel = modal.querySelector('[data-client-secret-label]');
    var secretInput = form.querySelector('input[name="clientSecret"]');

    secretInput.value = '';
    switchTab(modal, 'basic');
    if (mode === 'edit') {
      var cid = btn.getAttribute('data-client-id') || '';
      form.setAttribute('action', '/admin/clients/' + encodeURIComponent(cid));
      titleEl.textContent = '编辑客户端';
      subEl.textContent = 'Secret 留空表示沿用原哈希；变更后即时生效。';
      submitEl.textContent = '保存修改';
      createWrap.hidden = true;
      editWrap.hidden = false;
      idInput.disabled = true;
      idInput.required = false;
      idStatic.textContent = cid;
      secretLabel.textContent = '重置 Client Secret（留空不修改）';
      secretInput.required = false;
      secretInput.placeholder = '留空则保持原密钥';
      form.querySelector('input[name="clientName"]').value = btn.getAttribute('data-client-name') || '';
      form.querySelector('textarea[name="redirectUri"]').value = btn.getAttribute('data-redirect-uri') || '';
      form.querySelector('input[name="postLogoutRedirectUri"]').value = btn.getAttribute('data-post-logout-uri') || '';
      form.querySelector('input[name="accessTokenTtlMinutes"]').value = btn.getAttribute('data-ttl') || '';
      setRadio(form, 'requirePkce', btn.getAttribute('data-pkce') || 'true');
      setRadio(form, 'requireConsent', btn.getAttribute('data-consent') || 'true');
      setRadio(form, 'enableClientCredentials', btn.getAttribute('data-m2m') || 'false');
    } else {
      form.setAttribute('action', '/admin/clients');
      titleEl.textContent = '注册客户端';
      subEl.textContent = '纯 M2M 服务可留空 Redirect URI。';
      submitEl.textContent = '立即注册';
      createWrap.hidden = false;
      editWrap.hidden = true;
      idInput.disabled = false;
      idInput.required = true;
      idInput.value = '';
      secretLabel.textContent = 'Client Secret';
      secretInput.required = true;
      secretInput.placeholder = '建议用随机长串，通过环境变量注入';
      form.querySelector('input[name="clientName"]').value = '';
      form.querySelector('textarea[name="redirectUri"]').value = '';
      form.querySelector('input[name="postLogoutRedirectUri"]').value = '';
      form.querySelector('input[name="accessTokenTtlMinutes"]').value = '';
      setRadio(form, 'requirePkce', 'true');
      setRadio(form, 'requireConsent', 'true');
      setRadio(form, 'enableClientCredentials', 'false');
    }
    openModal('clientModal');
  }

  function openConfirmModal(btn) {
    var modal = document.getElementById('confirmModal');
    var form = document.getElementById('confirmModalForm');
    if (!modal || !form) return;
    form.setAttribute('action', btn.getAttribute('data-confirm-action') || '/');
    modal.querySelector('[data-confirm-title]').textContent =
      btn.getAttribute('data-confirm-title') || '确认操作';
    modal.querySelector('[data-confirm-message]').textContent =
      btn.getAttribute('data-confirm-message') || '此操作将立即生效。';
    var okBtn = modal.querySelector('[data-confirm-submit]');
    okBtn.textContent = btn.getAttribute('data-confirm-ok') || '确认';
    okBtn.className = 'btn ' + (btn.getAttribute('data-confirm-tone') === 'danger' ? 'btn-danger-solid' : 'btn-primary');
    openModal('confirmModal');
  }

  function openAuditDrawer(row) {
    var drawer = document.getElementById('auditDrawer');
    if (!drawer) return;
    var badge = drawer.querySelector('[data-audit-badge]');
    badge.textContent = row.getAttribute('data-label-text') || '';
    badge.className = 'badge ' + (row.getAttribute('data-badge-class') || 'badge-off');

    drawer.querySelector('[data-audit-time]').textContent = row.getAttribute('data-time') || '—';
    drawer.querySelector('[data-audit-actor]').textContent = row.getAttribute('data-actor') || '—';
    drawer.querySelector('[data-audit-code]').textContent = row.getAttribute('data-action') || '—';

    var target = row.getAttribute('data-target') || '';
    drawer.querySelector('[data-audit-target]').textContent = target || '—';
    var targetCopy = drawer.querySelector('[data-audit-copy-target]');
    targetCopy.setAttribute('data-copy', target);
    targetCopy.hidden = !target;

    var ip = row.getAttribute('data-ip') || '';
    drawer.querySelector('[data-audit-ip]').textContent = ip || '—';
    var ipCopy = drawer.querySelector('[data-audit-copy-ip]');
    ipCopy.setAttribute('data-copy', ip);
    ipCopy.hidden = !ip;

    var rawDetail = row.getAttribute('data-detail') || '';
    var kvBox = drawer.querySelector('[data-audit-kv]');
    var kvLabel = drawer.querySelector('[data-audit-kv-label]');
    var rawBox = drawer.querySelector('[data-audit-raw]');
    var rawCopy = drawer.querySelector('[data-audit-copy-detail]');
    rawBox.textContent = rawDetail || '—';
    rawCopy.setAttribute('data-copy', rawDetail);
    rawCopy.hidden = !rawDetail;

    kvBox.innerHTML = '';
    var pairs = rawDetail
      ? rawDetail.split(/,\s*/).filter(function (part) { return part.indexOf('=') > 0; })
      : [];
    if (pairs.length > 0) {
      kvBox.hidden = false;
      if (kvLabel) kvLabel.hidden = false;
      pairs.forEach(function (pair) {
        var idx = pair.indexOf('=');
        var rowEl = document.createElement('div');
        rowEl.className = 'detail-row';
        var kEl = document.createElement('span');
        kEl.className = 'detail-k cell-mono';
        kEl.textContent = pair.slice(0, idx).trim();
        var vEl = document.createElement('span');
        vEl.className = 'detail-v cell-mono';
        vEl.textContent = pair.slice(idx + 1).trim() || '—';
        rowEl.appendChild(kEl);
        rowEl.appendChild(vEl);
        kvBox.appendChild(rowEl);
      });
    } else {
      kvBox.hidden = true;
      if (kvLabel) kvLabel.hidden = true;
    }

    drawer.classList.add('is-open');
    drawer.setAttribute('aria-hidden', 'false');
    syncBodyScroll();
  }

  function buildCopyDone(copyBtn, original) {
    return function () {
      copyBtn.textContent = '已复制';
      copyBtn.classList.add('is-copied');
      setTimeout(function () {
        copyBtn.textContent = original;
        copyBtn.classList.remove('is-copied');
      }, 1500);
    };
  }

  function fallbackCopy(text, onDone) {
    var ta = document.createElement('textarea');
    ta.value = text;
    ta.setAttribute('readonly', '');
    ta.style.position = 'fixed';
    ta.style.opacity = '0';
    document.body.appendChild(ta);
    ta.select();
    try {
      document.execCommand('copy');
      onDone();
    } finally {
      document.body.removeChild(ta);
    }
  }

  document.addEventListener('click', function (e) {
    var pwdBtn = e.target.closest('[data-toggle-password]');
    if (pwdBtn) {
      var input = document.getElementById(pwdBtn.getAttribute('data-toggle-password'));
      if (!input) return;
      var showing = input.type === 'text';
      input.type = showing ? 'password' : 'text';
      pwdBtn.setAttribute('aria-pressed', String(!showing));
      pwdBtn.setAttribute('aria-label', showing ? '显示密码' : '隐藏密码');
      pwdBtn.innerHTML = showing ? EYE_OPEN : EYE_OFF;
      input.focus({ preventScroll: true });
      return;
    }

    var copyBtn = e.target.closest('[data-copy]');
    if (copyBtn) {
      e.stopPropagation();
      var text = copyBtn.getAttribute('data-copy') || '';
      if (!text) return;
      var done = buildCopyDone(copyBtn, copyBtn.textContent);
      if (navigator.clipboard && navigator.clipboard.writeText) {
        navigator.clipboard.writeText(text).then(done).catch(function () { fallbackCopy(text, done); });
      } else {
        fallbackCopy(text, done);
      }
      return;
    }

    var dismissBtn = e.target.closest('[data-dismiss-alert]');
    if (dismissBtn) {
      var alertEl = dismissBtn.closest('.alert');
      if (alertEl) alertEl.remove();
      return;
    }

    var cancelBtn = e.target.closest('[data-consent-cancel]');
    if (cancelBtn) {
      if (window.history.length > 1) window.history.back();
      else window.location.href = '/';
      return;
    }

    var userBtn = e.target.closest('[data-user-modal]');
    if (userBtn) {
      prepareUserModal(userBtn);
      return;
    }

    var clientBtn = e.target.closest('[data-client-modal]');
    if (clientBtn) {
      prepareClientModal(clientBtn);
      return;
    }

    var confirmBtn = e.target.closest('[data-confirm-action]');
    if (confirmBtn) {
      openConfirmModal(confirmBtn);
      return;
    }

    var openBtn = e.target.closest('[data-open-modal]');
    if (openBtn) {
      openModal(openBtn.getAttribute('data-open-modal'));
      return;
    }

    if (e.target.closest('[data-close-modal], [data-close-drawer]')) {
      closeAllOverlays();
      return;
    }

    if (e.target.classList.contains('modal-backdrop') || e.target.classList.contains('drawer-backdrop')) {
      closeAllOverlays();
      return;
    }

    var popToggle = e.target.closest('[data-popover-toggle]');
    if (popToggle) {
      var pop = document.getElementById(popToggle.getAttribute('data-popover-toggle'));
      if (pop) {
        var willOpen = !pop.classList.contains('is-open');
        closePopovers(willOpen ? pop : null);
        pop.classList.toggle('is-open', willOpen);
        popToggle.setAttribute('aria-expanded', String(willOpen));
      }
      return;
    }

    if (!e.target.closest('.popover')) {
      closePopovers();
    }

    var tabBtn = e.target.closest('[data-tab-target]');
    if (tabBtn) {
      switchTab(tabBtn.closest('[data-tabs]'), tabBtn.getAttribute('data-tab-target'));
      return;
    }

    var acctTab = e.target.closest('[data-account-tab-btn]');
    if (acctTab) {
      var targetTab = acctTab.getAttribute('data-account-tab-btn');
      var bento = document.getElementById('accountBento');
      if (bento && targetTab) {
        bento.setAttribute('data-active-tab', targetTab);
        document.querySelectorAll('[data-account-tab-btn]').forEach(function (b) {
          var active = b === acctTab;
          b.classList.toggle('is-active', active);
          b.setAttribute('aria-selected', String(active));
        });
      }
      return;
    }

    var presetBtn = e.target.closest('[data-set-value]');
    if (presetBtn) {
      var targetInput = document.querySelector(presetBtn.getAttribute('data-set-value'));
      if (targetInput) {
        targetInput.value = presetBtn.getAttribute('data-value') || '';
        targetInput.focus({ preventScroll: true });
      }
      return;
    }

    var auditRow = e.target.closest('[data-audit-row]');
    if (auditRow && !e.target.closest('button, a')) {
      openAuditDrawer(auditRow);
    }
  });

  document.addEventListener('keydown', function (e) {
    if (e.key === 'Escape') {
      closeAllOverlays();
      return;
    }
    if (e.key === 'Enter' || e.key === ' ') {
      var auditRow = e.target.closest('[data-audit-row]');
      if (auditRow && e.target === auditRow) {
        e.preventDefault();
        openAuditDrawer(auditRow);
      }
    }
  });

  // 弹窗内含 Tabs 时，拦截提交前若隐藏页签有无效必填项，自动切回并聚焦提示
  document.addEventListener('click', function (e) {
    var submitBtn = e.target.closest('button[type="submit"]');
    if (!submitBtn) return;
    var form = submitBtn.closest('form');
    if (!form) return;
    var invalid = form.querySelector(':invalid');
    if (!invalid) return;
    var panel = invalid.closest('[data-tab-panel]');
    if (panel && panel.hidden) {
      e.preventDefault();
      switchTab(form.closest('[data-tabs]') || panel.closest('[data-tabs]'), panel.getAttribute('data-tab-panel'));
      setTimeout(function () {
        invalid.focus();
        if (typeof form.reportValidity === 'function') form.reportValidity();
      }, 20);
    }
  });

  // 防重复提交
  document.addEventListener('submit', function (e) {
    var form = e.target;
    if (!(form instanceof HTMLFormElement) || e.defaultPrevented) return;
    if ((form.getAttribute('method') || 'get').toLowerCase() !== 'post') return;
    var btn = form.querySelector('button[type="submit"], button:not([type])');
    if (!btn || btn.disabled) return;
    setTimeout(function () {
      if (!e.defaultPrevented) {
        btn.disabled = true;
        btn.setAttribute('aria-busy', 'true');
      }
    }, 0);
  });

  window.addEventListener('pageshow', function () {
    document.querySelectorAll('button[aria-busy="true"]').forEach(function (btn) {
      btn.disabled = false;
      btn.removeAttribute('aria-busy');
    });
  });
})();
