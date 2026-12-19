/* ==========================================================================
   AIDP 渐进增强交互脚本（零依赖、离线可用）
   --------------------------------------------------------------------------
   1. 密码显隐切换（[data-toggle-password]）
   2. 一键复制（[data-copy]）
   3. 提示条关闭（[data-dismiss-alert]）
   4. 防重复提交（尊重 confirm() 取消与原生表单校验）
   5. 授权确认页「拒绝」安全回退（history 不可用时回首页）
   ========================================================================== */
(function () {
  'use strict';

  var EYE_OPEN =
    '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M12 5C6.5 5 2 9.2 1 12c1 2.8 5.5 7 11 7s10-4.2 11-7c-1-2.8-5.5-7-11-7zm0 11.5a4.5 4.5 0 1 1 0-9 4.5 4.5 0 0 1 0 9zm0-7a2.5 2.5 0 1 0 0 5 2.5 2.5 0 0 0 0-5z"/></svg>';
  var EYE_OFF =
    '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M3.3 2 2 3.3l3.1 3.1C3.1 8 1.6 10.1 1 12c1 2.8 5.5 7 11 7 2 0 3.8-.5 5.4-1.4l3.3 3.4 1.3-1.3L3.3 2zM12 16.5a4.5 4.5 0 0 1-4.5-4.5c0-.6.1-1.2.4-1.8l1.6 1.6a2.5 2.5 0 0 0 2.7 2.7l1.6 1.6c-.6.3-1.2.4-1.8.4zm0-11.5c5.5 0 10 4.2 11 7-.5 1.4-1.6 3.1-3.2 4.5l-2.6-2.6c.5-.6.8-1.2.8-1.9a4.5 4.5 0 0 0-4.5-4.5c-.7 0-1.3.3-1.9.8L9 5.7C9.9 5.2 10.9 5 12 5z"/></svg>';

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
      var text = copyBtn.getAttribute('data-copy') || '';
      if (!text) return;
      var original = copyBtn.textContent;
      var done = function () {
        copyBtn.textContent = '已复制';
        copyBtn.classList.add('is-copied');
        setTimeout(function () {
          copyBtn.textContent = original;
          copyBtn.classList.remove('is-copied');
        }, 1600);
      };
      if (navigator.clipboard && navigator.clipboard.writeText) {
        navigator.clipboard.writeText(text).then(done).catch(function () {
          fallbackCopy(text, done);
        });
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
      if (window.history.length > 1) {
        window.history.back();
      } else {
        window.location.href = '/';
      }
    }
  });

  // 防重复提交：仅在表单未被 confirm() 拦截且通过原生校验后锁定按钮
  document.addEventListener('submit', function (e) {
    var form = e.target;
    if (!(form instanceof HTMLFormElement)) return;
    if (e.defaultPrevented) return;
    var method = (form.getAttribute('method') || 'get').toLowerCase();
    if (method !== 'post') return;
    var btn = form.querySelector('button[type="submit"], button:not([type])');
    if (!btn || btn.disabled) return;
    // 延后到微任务，避免影响浏览器将 submit button 的 name/value 随表单发出
    setTimeout(function () {
      if (!e.defaultPrevented) {
        btn.disabled = true;
        btn.setAttribute('aria-busy', 'true');
      }
    }, 0);
  });

  // bfcache 返回时恢复按钮可点击状态（例如浏览器点返回）
  window.addEventListener('pageshow', function () {
    document.querySelectorAll('button[aria-busy="true"]').forEach(function (btn) {
      btn.disabled = false;
      btn.removeAttribute('aria-busy');
    });
  });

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
})();
