(() => {
  const state = {
    lang: localStorage.getItem("ncis_lang") || "ru",
    token: localStorage.getItem("ncis_token") || "",
    user: null,
    currentView: "dashboard",
    selectedAppId: null,
    selectedAppTab: "docs",
    appFilterStage: "all",
    searchQuery: "",
    searchScope: "all",
    p12EntityHint: "legal",
    automationTab: "doc_types",
    auditTab: "portal",
    selectedChatAppId: null,
    chatSearch: "",
    selectedTicketId: null,
    supportTab: "tickets",
    supportFilterStatus: "all",
    supportFilterPriority: "all",
    supportFilterAssigned: "all",
    supportSearch: "",
    pollTimer: null,
    badgeTimer: null,
  };

  function clearPollTimer() {
    if (state.pollTimer) {
      clearInterval(state.pollTimer);
      state.pollTimer = null;
    }
  }

  function clearBadgeTimer() {
    if (state.badgeTimer) {
      clearInterval(state.badgeTimer);
      state.badgeTimer = null;
    }
  }

  function isReadOnlyAppRole(role) {
    return role === "auditor" || role === "tech_support";
  }

  function isSupportAgentRole(role) {
    return role === "tech_support" || role === "sys_admin";
  }

  // ==================== HELPERS ====================
  function t(key) {
    return (window.I18N[state.lang] && window.I18N[state.lang][key]) || window.I18N.ru[key] || key;
  }

  function esc(val) {
    if (val === null || val === undefined) return "";
    return String(val)
      .replace(/&/g, "&amp;")
      .replace(/</g, "&lt;")
      .replace(/>/g, "&gt;")
      .replace(/"/g, "&quot;")
      .replace(/'/g, "&#39;");
  }

  function formatMoney(v) {
    const n = Number(v || 0);
    return n.toLocaleString("ru-RU", { maximumFractionDigits: 0 }) + " ₸";
  }

  function formatDate(iso) {
    if (!iso) return "-";
    try {
      const d = new Date(iso);
      if (isNaN(d.getTime())) return iso;
      return d.toLocaleString(state.lang === "kz" ? "kk-KZ" : "ru-RU", {
        day: "2-digit",
        month: "2-digit",
        year: "numeric",
        hour: "2-digit",
        minute: "2-digit",
      });
    } catch {
      return iso;
    }
  }

  function formatTimeOnly(iso) {
    if (!iso) return "";
    try {
      const d = new Date(iso);
      if (isNaN(d.getTime())) return "";
      return d.toLocaleTimeString(state.lang === "kz" ? "kk-KZ" : "ru-RU", {
        hour: "2-digit",
        minute: "2-digit",
      });
    } catch {
      return "";
    }
  }

  function formatShortTimeOrDate(iso) {
    if (!iso) return "";
    try {
      const d = new Date(iso);
      if (isNaN(d.getTime())) return "";
      const now = new Date();
      if (d.toDateString() === now.toDateString()) {
        return d.toLocaleTimeString(state.lang === "kz" ? "kk-KZ" : "ru-RU", { hour: "2-digit", minute: "2-digit" });
      }
      return d.toLocaleDateString(state.lang === "kz" ? "kk-KZ" : "ru-RU", { day: "2-digit", month: "2-digit" });
    } catch {
      return "";
    }
  }

  function dateDayKey(iso) {
    if (!iso) return "";
    try {
      const d = new Date(iso);
      if (isNaN(d.getTime())) return "";
      return `${d.getFullYear()}-${d.getMonth()}-${d.getDate()}`;
    } catch {
      return "";
    }
  }

  function formatDateSeparator(iso) {
    if (!iso) return "";
    try {
      const d = new Date(iso);
      if (isNaN(d.getTime())) return "";
      const now = new Date();
      const yesterday = new Date(now);
      yesterday.setDate(now.getDate() - 1);
      if (d.toDateString() === now.toDateString()) return state.lang === "kz" ? "Бүгін" : "Сегодня";
      if (d.toDateString() === yesterday.toDateString()) return state.lang === "kz" ? "Кеше" : "Вчера";
      return d.toLocaleDateString(state.lang === "kz" ? "kk-KZ" : "ru-RU", {
        day: "numeric",
        month: "long",
        year: "numeric",
      });
    } catch {
      return "";
    }
  }

  function stageDotLabel(status) {
    const labelMap = {
      application: t("stage_application"),
      revision_required: t("stage_revision_required"),
      contract_signing: t("stage_contract_signing"),
      in_progress: t("stage_in_progress"),
      avr_signing: t("stage_avr_signing"),
      completed: t("stage_completed"),
    };
    const label = labelMap[status] || status;
    return `<span class="status-dot-label"><span class="status-dot dot-${esc(status)}"></span>${esc(label)}</span>`;
  }

  function applyStaticIcons() {
    document.querySelectorAll("[data-icon]").forEach((el) => {
      const size = Number(el.dataset.size || 18);
      el.innerHTML = window.icon(el.dataset.icon, size);
    });
  }

  function formatSize(bytes) {
    const b = Number(bytes || 0);
    if (b < 1024) return `${b} B`;
    if (b < 1024 * 1024) return `${(b / 1024).toFixed(1)} KB`;
    return `${(b / (1024 * 1024)).toFixed(2)} MB`;
  }

  function stageBadge(status) {
    const map = {
      application: ["badge-app", t("stage_application")],
      revision_required: ["badge-rev", t("stage_revision_required")],
      contract_signing: ["badge-contract", t("stage_contract_signing")],
      in_progress: ["badge-progress", t("stage_in_progress")],
      avr_signing: ["badge-avr", t("stage_avr_signing")],
      completed: ["badge-done", t("stage_completed")],
    };
    const [cls, label] = map[status] || ["badge-neutral", status];
    return `<span class="badge ${cls}">${esc(label)}</span>`;
  }

  function remarkBadge(status) {
    const clsMap = {
      prepared: "badge-neutral",
      sent: "badge-contract",
      answered: "badge-app",
      accepted: "badge-done",
      rejected: "badge-rev",
      closed: "badge-done",
    };
    return `<span class="badge ${clsMap[status] || "badge-neutral"}">${esc(t("remark_" + status))}</span>`;
  }

  function supportStatusBadge(status) {
    const clsMap = {
      open: "badge-rev",
      in_progress: "badge-progress",
      waiting_user: "badge-contract",
      resolved: "badge-done",
      closed: "badge-neutral",
    };
    return `<span class="badge ${clsMap[status] || "badge-neutral"}">${esc(t("sup_" + status))}</span>`;
  }

  function priorityBadge(priority) {
    return `<span class="badge badge-prio-${esc(priority || "normal")}">${esc(t("prio_" + (priority || "normal")))}</span>`;
  }

  function categoryLabel(cat) {
    return t("cat_" + (cat || "other"));
  }

  function sideBadge(side) {
    if (side === "customer") return `<span class="badge badge-fl">Заказчик</span>`;
    if (side === "operator") return `<span class="badge badge-neutral">Оператор</span>`;
    return `<span class="badge badge-support">Исполнитель</span>`;
  }

  async function refreshUnreadBadges() {
    if (!state.token || !state.user) return;
    try {
      const data = await api("/api/notifications/summary");
      const chatEl = document.getElementById("nav-badge-chat");
      const supEl = document.getElementById("nav-badge-support");
      if (chatEl) {
        const c = Number(data.chat_unread || 0);
        chatEl.textContent = c > 99 ? "99+" : String(c);
        chatEl.classList.toggle("hidden", c <= 0);
      }
      if (supEl) {
        const s = data.is_support_agent ? Number(data.open_support_tickets || 0) : Number(data.support_unread || 0);
        supEl.textContent = s > 99 ? "99+" : String(s);
        supEl.classList.toggle("hidden", s <= 0);
      }
    } catch {
      // ignore transient errors
    }
  }

  function toast(msg, type = "info") {
    const box = document.getElementById("toast-container");
    const el = document.createElement("div");
    el.className = `toast ${type}`;
    el.textContent = msg;
    box.appendChild(el);
    setTimeout(() => el.remove(), 4200);
  }

  async function api(path, options = {}) {
    const headers = options.headers ? { ...options.headers } : {};
    if (state.token) {
      headers["Authorization"] = `Bearer ${state.token}`;
    }
    if (options.body && !(options.body instanceof FormData) && !headers["Content-Type"]) {
      headers["Content-Type"] = "application/json";
    }
    const resp = await fetch(path, { ...options, headers });
    let data = null;
    try {
      data = await resp.json();
    } catch {
      data = {};
    }
    if (!resp.ok) {
      const detail = (data && (data.detail || data.message)) || `Ошибка HTTP ${resp.status}`;
      if (resp.status === 401 && path !== "/api/auth/login-p12" && path !== "/api/auth/login-demo") {
        clearSession();
      }
      throw new Error(typeof detail === "string" ? detail : JSON.stringify(detail));
    }
    return data;
  }

  function openModal(title, htmlContent) {
    document.getElementById("modal-title").textContent = title;
    document.getElementById("modal-body").innerHTML = htmlContent;
    document.getElementById("modal-backdrop").classList.remove("hidden");
  }

  function closeModal() {
    document.getElementById("modal-backdrop").classList.add("hidden");
  }

  function applyStaticI18n() {
    document.querySelectorAll("[data-i18n]").forEach((el) => {
      el.textContent = t(el.dataset.i18n);
    });
    document.querySelectorAll("[data-i18n-placeholder]").forEach((el) => {
      el.placeholder = t(el.dataset.i18nPlaceholder);
    });
    document.querySelectorAll(".lang-btn").forEach((btn) => {
      btn.classList.toggle("active", btn.dataset.lang === state.lang);
    });
  }

  function setSession(token, user) {
    state.token = token;
    state.user = user;
    state.selectedChatAppId = null;
    state.selectedTicketId = null;
    localStorage.setItem("ncis_token", token);
    renderUserHeader();
    document.getElementById("auth-screen").classList.add("hidden");
    document.getElementById("app-shell").classList.remove("hidden");
    clearBadgeTimer();
    refreshUnreadBadges();
    state.badgeTimer = setInterval(refreshUnreadBadges, 15000);
    const defaultView = user.role === "tech_support" ? "support" : "dashboard";
    navigate(defaultView);
  }

  function clearSession() {
    clearPollTimer();
    clearBadgeTimer();
    state.token = "";
    state.user = null;
    localStorage.removeItem("ncis_token");
    document.getElementById("app-shell").classList.add("hidden");
    document.getElementById("auth-screen").classList.remove("hidden");
    loadDemoKeys();
  }

  function renderUserHeader() {
    if (!state.user) return;
    const u = state.user;
    document.getElementById("sidebar-avatar").textContent = (u.full_name || "U")[0].toUpperCase();
    document.getElementById("sidebar-user-name").textContent = u.full_name;
    document.getElementById("sidebar-user-role").textContent =
      state.lang === "kz" ? (u.role_label_kz || u.role) : (u.role_label_ru || u.role);
    const idLabel = u.entity_type === "legal" && u.org_bin ? `ЮЛ · БИН ${u.org_bin}` : `ФЛ · ИИН ${u.iin}`;
    document.getElementById("sidebar-user-id").textContent = idLabel;
    document.getElementById("ecp-status-pill").innerHTML =
      `${window.icon("shield-check", 15)}<span>ЭЦП (${u.entity_type === "legal" ? "ЮЛ" : "ФЛ"}): № ${esc((u.certificate_serial || "ACTIVE").slice(0, 8))}</span>`;

    const newAppBtn = document.getElementById("topbar-new-app-btn");
    newAppBtn.classList.toggle("hidden", isReadOnlyAppRole(u.role));
  }

  // ==================== AUTH SCREEN ====================
  async function loadDemoKeys() {
    const listEl = document.getElementById("demo-keys-list");
    listEl.innerHTML = `<div class="skel-block"><i class="skel w60"></i><i class="skel w90"></i><i class="skel w75"></i><i class="skel w40"></i></div>`;
    try {
      const data = await fetch("/api/auth/demo-keys").then((r) => r.json());
      listEl.innerHTML = (data.keys || [])
        .map((k) => {
          const isLegal = k.entity_type === "legal";
          const isSupport = k.role === "tech_support";
          const orgLine = isLegal && k.org_name ? `${esc(k.org_name)} (БИН ${esc(k.org_bin)})` : `Физическое лицо (ИИН ${esc(k.iin)})`;
          return `
            <div class="demo-key-card ${isSupport ? "support-card" : ""}">
              <div class="demo-key-info">
                <strong>
                  ${esc(k.full_name)}
                  <span class="badge ${isLegal ? "badge-ul" : "badge-fl"}">${isLegal ? "ЮЛ" : "ФЛ"}</span>
                  ${isSupport ? `<span class="badge badge-support">${window.icon("life-buoy", 13)} Техподдержка</span>` : ""}
                </strong>
                <div class="demo-key-meta">${esc(state.lang === "kz" ? k.role_label_kz : k.role_label_ru)} · ${orgLine}</div>
              </div>
              <div class="demo-key-actions">
                ${k.has_p12 ? `<a class="btn btn-outline btn-sm" href="/api/auth/demo-keys/${k.id}/download" title="Скачать файл ключа .p12 (пароль 123456)">.p12</a>` : ""}
                <button class="btn ${isSupport ? "btn-teal" : "btn-primary"} btn-sm" data-demo-login="${k.id}">Войти ЭЦП</button>
              </div>
            </div>
          `;
        })
        .join("");

      listEl.querySelectorAll("[data-demo-login]").forEach((btn) => {
        btn.addEventListener("click", async () => {
          const uid = Number(btn.dataset.demoLogin);
          try {
            const res = await api("/api/auth/login-demo", {
              method: "POST",
              body: JSON.stringify({ user_id: uid, password: "123456" }),
            });
            toast(`Вход по ЭЦП выполнен: ${res.user.full_name}`, "success");
            setSession(res.token, res.user);
          } catch (err) {
            toast(err.message, "error");
          }
        });
      });
    } catch (err) {
      listEl.innerHTML = `<div class="muted">Не удалось загрузить ключи: ${esc(err.message)}</div>`;
    }
  }

  function setupAuthEvents() {
    document.querySelectorAll(".auth-tab").forEach((tab) => {
      tab.addEventListener("click", () => {
        const target = tab.dataset.authTab;
        document.querySelectorAll(".auth-tab").forEach((b) => b.classList.toggle("active", b === tab));
        document.querySelectorAll(".auth-tab-body").forEach((b) => b.classList.toggle("active", b.id === `auth-tab-${target}`));
      });
    });

    document.querySelectorAll("#p12-entity-toggle .seg-btn").forEach((btn) => {
      btn.addEventListener("click", () => {
        state.p12EntityHint = btn.dataset.val;
        document.querySelectorAll("#p12-entity-toggle .seg-btn").forEach((b) => b.classList.toggle("active", b === btn));
      });
    });

    const p12FileInput = document.getElementById("p12-file-input");
    const p12ClearBtn = document.getElementById("p12-file-clear");
    const syncP12Clear = () => {
      p12ClearBtn.classList.toggle("hidden", !p12FileInput.files.length);
    };
    p12FileInput.addEventListener("change", syncP12Clear);
    syncP12Clear();
    p12ClearBtn.addEventListener("click", () => {
      p12FileInput.value = "";
      syncP12Clear();
      document.getElementById("p12-inspect-out").textContent = "";
    });

    const inspectBtn = document.getElementById("p12-inspect-btn");
    if (inspectBtn) inspectBtn.addEventListener("click", async () => {
      const f = document.getElementById("p12-file-input").files[0];
      if (!f) return toast("Выберите файл .p12 / .pfx", "error");
      const fd = new FormData();
      fd.append("file", f);
      fd.append("password", document.getElementById("p12-password-input").value);
      try {
        const c = await api("/api/auth/inspect-p12", { method: "POST", body: fd });
        document.getElementById("p12-inspect-out").innerHTML = `
          <div><b>${esc(c.full_name)}</b> · ${c.entity_type === "legal" ? "ЮЛ" : "ФЛ"}</div>
          <div>ИИН: ${esc(c.iin)} ${c.org_bin ? `· БИН: ${esc(c.org_bin)}` : ""}</div>
          <div>${esc(c.org_name || "")}</div>
          <div>Серт. №: <span class="mono">${esc(c.cert_serial)}</span></div>
          <div>Издатель: ${esc(c.cert_issuer)} · ${esc(c.key_algo)}</div>
          <div>Действует: ${esc(c.valid_from)} - ${esc(c.valid_to)}</div>`;
      } catch (err) {
        document.getElementById("p12-inspect-out").textContent = "";
        toast(err.message, "error");
      }
    });

    document.getElementById("p12-login-form").addEventListener("submit", async (e) => {
      e.preventDefault();
      const fileInput = document.getElementById("p12-file-input");
      const pass = document.getElementById("p12-password-input").value;
      if (!fileInput.files.length) {
        toast("Выберите файл сертификата .p12 или .pfx", "error");
        return;
      }
      const fd = new FormData();
      fd.append("file", fileInput.files[0]);
      fd.append("password", pass);
      fd.append("entity_type_hint", state.p12EntityHint);
      try {
        let res;
        try {
          res = await api("/api/auth/login-p12", { method: "POST", body: fd });
        } catch (err) {
          if (err.message !== "NEED_ROLE") throw err;
          // Сертификат подтверждён, но пользователя нет в системе - спрашиваем, кем регистрировать
          const asExecutor = confirm("Вас нет в системе.\n\nOK - войти как ИСПОЛНИТЕЛЬ (экспертная организация)\nОтмена - войти как ЗАКАЗЧИК");
          fd.set("account_kind", asExecutor ? "executor" : "customer");
          res = await api("/api/auth/login-p12", { method: "POST", body: fd });
        }
        toast(`Сертификат ЭЦП подтверждён (${res.certificate.serial.slice(0, 10)})`, "success");
        setSession(res.token, res.user);
      } catch (err) {
        toast(err.message, "error");
      }
    });

    const regEntity = document.getElementById("reg-entity-type");
    const regKind = document.getElementById("reg-account-kind");
    const legalFields = document.getElementById("reg-legal-fields");
    function toggleRegLegal() {
      const show = regEntity.value === "legal" || regKind.value === "executor";
      if (regKind.value === "executor") regEntity.value = "legal";
      legalFields.classList.toggle("hidden", !show);
    }
    regEntity.addEventListener("change", toggleRegLegal);
    regKind.addEventListener("change", toggleRegLegal);

    document.getElementById("register-ecp-form").addEventListener("submit", async (e) => {
      e.preventDefault();
      const payload = {
        entity_type: regEntity.value,
        account_kind: regKind.value,
        full_name: document.getElementById("reg-fullname").value.trim(),
        iin: document.getElementById("reg-iin").value.trim(),
        org_name: document.getElementById("reg-org-name").value.trim(),
        org_bin: document.getElementById("reg-org-bin").value.trim(),
        region: document.getElementById("reg-region").value.trim(),
        password: document.getElementById("reg-password").value,
      };
      try {
        const res = await api("/api/auth/register-ecp", {
          method: "POST",
          body: JSON.stringify(payload),
        });
        toast("Выпущена новая ЭЦП (.p12) и выполнен вход!", "success");
        setSession(res.token, res.user);
      } catch (err) {
        toast(err.message, "error");
      }
    });
  }

  // ==================== NAVIGATION ====================
  function setFixedViewport(isFixed) {
    const vc = document.getElementById("view-container");
    if (vc) vc.classList.toggle("view-fixed", Boolean(isFixed));
  }

  function navigate(view, params = {}) {
    clearPollTimer();
    state.currentView = view;
    if (params.appId !== undefined) state.selectedAppId = params.appId;
    if (params.appTab !== undefined) state.selectedAppTab = params.appTab;
    if (params.stage !== undefined) state.appFilterStage = params.stage;
    if (params.searchQuery !== undefined) state.searchQuery = params.searchQuery;
    if (params.chatAppId !== undefined) state.selectedChatAppId = params.chatAppId;
    if (params.ticketId !== undefined) state.selectedTicketId = params.ticketId;

    setFixedViewport(view === "chat" || (view === "support" && state.supportTab !== "diagnostics"));

    document.querySelectorAll(".nav-item").forEach((btn) => {
      btn.classList.toggle("active", btn.dataset.view === view || (view === "app_detail" && btn.dataset.view === "applications"));
    });

    switch (view) {
      case "dashboard":
        renderDashboard();
        break;
      case "applications":
        renderApplicationsList();
        break;
      case "app_detail":
        renderApplicationDetail(state.selectedAppId);
        break;
      case "search":
        renderSearchPage();
        break;
      case "chat":
        renderChatHubPage();
        break;
      case "support":
        renderSupportPage();
        break;
      case "customers":
        renderCustomersPage();
        break;
      case "executors":
        renderExecutorsPage();
        break;
      case "automation":
        renderAutomationPage();
        break;
      case "audit":
        renderAuditPage();
        break;
      default:
        renderDashboard();
    }
    refreshUnreadBadges();
  }

  // ==================== VIEW 1: DASHBOARD ====================
  async function renderDashboard() {
    const container = document.getElementById("view-container");
    container.innerHTML = `<div class="skel-block"><i class="skel w60"></i><i class="skel w90"></i><i class="skel w75"></i><i class="skel w40"></i></div>`;
    try {
      const [summary, appsData] = await Promise.all([
        api("/api/analytics/summary"),
        api("/api/applications"),
      ]);
      const k = summary.kpi;
      const orgBadge = state.user.role === "tech_support"
        ? "Режим технической поддержки (диагностика и просмотр)"
        : state.user.executor_name
        ? `Изоляция организации: ${esc(state.user.executor_name)}`
        : state.user.customer_name
        ? `Личный кабинет заказчика: ${esc(state.user.customer_name)}`
        : "Режим оператора / контроля Палаты (СРО)";

      container.innerHTML = `
        <div class="page-header">
          <div>
            <h2>${state.lang === "kz" ? "Жүйенің шолу тақтасы" : "Обзор и аналитика НЦИС-КВЭ"}</h2>
            <p>${orgBadge}</p>
          </div>
          <div style="display:flex;gap:8px;flex-wrap:wrap;">
            <button class="btn btn-outline" id="dash-go-search">${window.icon("search", 15)} ${t("nav_search")}</button>
            ${!isReadOnlyAppRole(state.user.role) ? `<button class="btn btn-primary" id="dash-new-app">${t("btn_new_app")}</button>` : ""}
          </div>
        </div>

        <div class="pipeline-bar">
          <div class="pipeline-step" data-jump-stage="application">
            <div class="pipeline-step-num">Этап 1</div>
            <div class="pipeline-step-name">1. ${t("stage_application")}</div>
            <div class="pipeline-step-count">${k.application}</div>
          </div>
          <div class="pipeline-step" data-jump-stage="contract_signing">
            <div class="pipeline-step-num">Этап 2</div>
            <div class="pipeline-step-name">2. ${t("stage_contract_signing")}</div>
            <div class="pipeline-step-count">${k.contract_signing}</div>
          </div>
          <div class="pipeline-step" data-jump-stage="in_progress">
            <div class="pipeline-step-num">Этап 3</div>
            <div class="pipeline-step-name">3. ${t("stage_in_progress")}</div>
            <div class="pipeline-step-count">${k.in_progress}</div>
          </div>
          <div class="pipeline-step done" data-jump-stage="avr_signing">
            <div class="pipeline-step-num">Этап 4</div>
            <div class="pipeline-step-name">4. АВР / Завершено</div>
            <div class="pipeline-step-count">${k.avr_signing} / ${k.completed}</div>
          </div>
        </div>

        <div class="kpi-grid">
          <div class="kpi-card">
            <div class="kpi-label">Всего доступных заявок</div>
            <div class="kpi-value">${k.total_applications}</div>
            <div class="kpi-sub">Открытых замечаний: ${k.open_remarks}</div>
          </div>
          <div class="kpi-card">
            <div class="kpi-label">Объём договоров экспертизы</div>
            <div class="kpi-value" style="font-size:1.35rem">${formatMoney(k.total_contract_sum)}</div>
            <div class="kpi-sub">Подписано ЭЦП документов: ${k.signed_ecp_documents}</div>
          </div>
          <div class="kpi-card">
            <div class="kpi-label">База заказчиков (отдельная БД)</div>
            <div class="kpi-value">${k.customers_count}</div>
            <div class="kpi-sub">Юр. лиц: ${k.customers_ul} · Физ. лиц: ${k.customers_fl}</div>
          </div>
          <div class="kpi-card">
            <div class="kpi-label">База исполнителей (СРО)</div>
            <div class="kpi-value">${k.executors_count}</div>
            <div class="kpi-sub">Загружено файлов ПСД: ${k.total_documents}</div>
          </div>
        </div>

        <div class="grid-2">
          <div class="card">
            <div class="card-title">
              <span>Последние заявки</span>
              <button class="btn btn-outline btn-sm" id="dash-all-apps">Все заявки →</button>
            </div>
            <div class="table-wrap">
              <table class="data-table">
                <thead>
                  <tr><th>Индив. №</th><th>Объект</th><th>Этап</th></tr>
                </thead>
                <tbody>
                  ${(appsData.items || []).slice(0, 6).map((a) => `
                    <tr class="clickable" data-open-app="${a.id}">
                      <td><span class="app-num-pill">${esc(a.application_number)}</span></td>
                      <td>
                        <strong>${esc(a.title)}</strong>
                        <div class="muted small">${esc(a.customer_name)} → ${esc(a.executor_name)}</div>
                      </td>
                      <td>${stageBadge(a.status)}</td>
                    </tr>
                  `).join("") || `<tr><td colspan="3" class="muted">Нет заявок в контуре доступа</td></tr>`}
                </tbody>
              </table>
            </div>
          </div>

          <div class="card">
            <div class="card-title">
              <span>Агрегированная нагрузка Палаты (ТЗ п. 5.6)</span>
              <span class="badge badge-neutral">Без раскрытия тайны</span>
            </div>
            <div class="table-wrap">
              <table class="data-table">
                <thead>
                  <tr><th>Экспертная организация</th><th>Регион</th><th>Всего</th><th>В работе</th><th>Завершено</th></tr>
                </thead>
                <tbody>
                  ${(summary.org_load || []).map((o) => `
                    <tr>
                      <td><strong>${esc(o.name)}</strong><div class="muted small">${esc(o.accreditation_no)}</div></td>
                      <td>${esc(o.region)}</td>
                      <td><strong>${o.total_cases}</strong></td>
                      <td>${o.active_cases || 0}</td>
                      <td>${o.completed_cases || 0}</td>
                    </tr>
                  `).join("")}
                </tbody>
              </table>
            </div>
          </div>
        </div>
      `;

      container.querySelectorAll("[data-jump-stage]").forEach((el) => {
        el.addEventListener("click", () => navigate("applications", { stage: el.dataset.jumpStage }));
      });
      container.querySelectorAll("[data-open-app]").forEach((tr) => {
        tr.addEventListener("click", () => navigate("app_detail", { appId: Number(tr.dataset.openApp) }));
      });
      document.getElementById("dash-go-search").addEventListener("click", () => navigate("search"));
      document.getElementById("dash-all-apps").addEventListener("click", () => navigate("applications", { stage: "all" }));
      const newBtn = document.getElementById("dash-new-app");
      if (newBtn) newBtn.addEventListener("click", openCreateApplicationModal);
    } catch (err) {
      container.innerHTML = `<div class="card">Ошибка загрузки: ${esc(err.message)}</div>`;
    }
  }

  // ==================== VIEW 2: APPLICATIONS LIST ====================
  async function renderApplicationsList() {
    const container = document.getElementById("view-container");
    container.innerHTML = `<div class="skel-block"><i class="skel w60"></i><i class="skel w90"></i><i class="skel w75"></i><i class="skel w40"></i></div>`;
    try {
      const qs = new URLSearchParams();
      if (state.appFilterStage && state.appFilterStage !== "all") qs.set("status", state.appFilterStage);
      const data = await api(`/api/applications?${qs.toString()}`);
      const sc = data.stage_counts || {};
      const totalAll = Object.values(sc).reduce((a, b) => a + b, 0);

      const stages = [
        ["all", `Все (${totalAll})`],
        ["application", `1. Заявка (${sc.application || 0})`],
        ["revision_required", `Доукомплектование (${sc.revision_required || 0})`],
        ["contract_signing", `2. Подписание договора (${sc.contract_signing || 0})`],
        ["in_progress", `3. В процессе работы (${sc.in_progress || 0})`],
        ["avr_signing", `4. Подписание АВР (${sc.avr_signing || 0})`],
        ["completed", `Завершено (${sc.completed || 0})`],
      ];

      container.innerHTML = `
        <div class="page-header">
          <div>
            <h2>${t("nav_applications")}</h2>
            <p>Каждой заявке присваивается уникальный индивидуальный номер (КВЭ-ГГГГ-XXXXX)</p>
          </div>
          ${!isReadOnlyAppRole(state.user.role) ? `<button class="btn btn-primary" id="apps-new-btn">${t("btn_new_app")}</button>` : ""}
        </div>

        <div class="tab-pills">
          ${stages.map(([st, lbl]) => `
            <button class="tab-pill ${state.appFilterStage === st ? "active" : ""}" data-stage="${st}">${esc(lbl)}</button>
          `).join("")}
        </div>

        <div class="card">
          <div class="table-wrap">
            <table class="data-table">
              <thead>
                <tr>
                  <th>Индивидуальный №</th>
                  <th>Объект и адрес</th>
                  <th>Заказчик</th>
                  <th>Исполнитель</th>
                  <th>Стоимость услуг</th>
                  <th>Этап процесса</th>
                  <th>Документы / Замечания</th>
                </tr>
              </thead>
              <tbody>
                ${(data.items || []).map((a) => `
                  <tr class="clickable" data-open-app="${a.id}">
                    <td>
                      <span class="app-num-pill">${esc(a.application_number)}</span>
                      <div class="muted small" style="margin-top:4px">${formatDate(a.created_at)}</div>
                    </td>
                    <td>
                      <strong>${esc(a.title)}</strong>
                      <div class="muted small">${esc(a.object_address)} · ${esc(a.project_stage)}</div>
                    </td>
                    <td>
                      <div>${esc(a.customer_name)}</div>
                      <div class="muted small">${a.customer_entity_type === "legal" ? "ЮЛ БИН" : "ФЛ ИИН"}: ${esc(a.customer_iin_bin)}</div>
                    </td>
                    <td>
                      <div>${esc(a.executor_name)}</div>
                      <div class="muted small">БИН: ${esc(a.executor_bin)}</div>
                    </td>
                    <td><strong>${formatMoney(a.contract_amount)}</strong></td>
                    <td>${stageBadge(a.status)}</td>
                    <td class="small muted">
                      <div>Файлов: <strong style="color:var(--text)">${a.docs_count}</strong></div>
                      <div>Замечаний: <strong style="color:var(--text)">${a.open_remarks_count}</strong> / ${a.total_remarks_count}</div>
                      <div>Сообщений: <strong style="color:var(--text)">${a.chat_messages_count || 0}</strong></div>
                    </td>
                  </tr>
                `).join("") || `<tr><td colspan="7" class="muted">Заявок на данном этапе не найдено</td></tr>`}
              </tbody>
            </table>
          </div>
        </div>
      `;

      container.querySelectorAll("[data-stage]").forEach((btn) => {
        btn.addEventListener("click", () => {
          state.appFilterStage = btn.dataset.stage;
          renderApplicationsList();
        });
      });
      container.querySelectorAll("[data-open-app]").forEach((tr) => {
        tr.addEventListener("click", () => navigate("app_detail", { appId: Number(tr.dataset.openApp) }));
      });
      const nb = document.getElementById("apps-new-btn");
      if (nb) nb.addEventListener("click", openCreateApplicationModal);
    } catch (err) {
      container.innerHTML = `<div class="card">Ошибка: ${esc(err.message)}</div>`;
    }
  }

  // ==================== CREATE APPLICATION MODAL ====================
  async function openCreateApplicationModal() {
    try {
      const [execData, custData] = await Promise.all([api("/api/executors"), api("/api/customers")]);
      const isCustomer = state.user.role === "customer";
      const custField = isCustomer
        ? `<div class="field"><span>Заказчик</span><input type="text" value="${esc(state.user.customer_name || state.user.full_name)}" disabled /></div>`
        : `<label class="field"><span>Заказчик (из базы заказчиков)</span>
             <select id="na-customer" required>
               ${(custData.items || []).map((c) => `<option value="${c.id}">${esc(c.name)} (${c.entity_type === "legal" ? "ЮЛ" : "ФЛ"}: ${esc(c.iin_bin)})</option>`).join("")}
             </select>
           </label>`;

      openModal(
        "Регистрация новой заявки на экспертизу",
        `
        <form id="new-app-form" class="form-stack">
          <p class="muted small">Системой автоматически будет присвоен индивидуальный номер вида <code>КВЭ-2026-XXXXX</code>.</p>
          <label class="field">
            <span>Наименование объекта строительства *</span>
            <input type="text" id="na-title" required placeholder="Например: Многоквартирный жилой комплекс «Алатау»" />
          </label>
          <div class="form-row-2">
            <label class="field">
              <span>Адрес объекта *</span>
              <input type="text" id="na-address" required placeholder="г. Астана, р-н Есиль, ул. ..." />
            </label>
            <label class="field">
              <span>Регион</span>
              <input type="text" id="na-region" value="г. Астана" />
            </label>
          </div>
          <div class="form-row-2">
            ${custField}
            <label class="field">
              <span>Исполнитель (из базы исполнителей) *</span>
              <select id="na-executor" required>
                ${(execData.items || []).map((e) => `<option value="${e.id}" ${state.user.executor_id === e.id ? "selected" : ""}>${esc(e.name)} (${esc(e.accreditation_no)})</option>`).join("")}
              </select>
            </label>
          </div>
          <div class="form-row-2">
            <label class="field">
              <span>Проектировщик</span>
              <input type="text" id="na-designer" placeholder="ТОО «ПроектСтрой»" />
            </label>
            <label class="field">
              <span>БИН проектировщика</span>
              <input type="text" id="na-designer-bin" maxlength="12" placeholder="140240011882" />
            </label>
          </div>
          <div class="form-row-3">
            <label class="field">
              <span>Стадия</span>
              <select id="na-stage">
                <option>Рабочий проект (РП)</option>
                <option>Проект (П)</option>
                <option>ТЭО</option>
              </select>
            </label>
            <label class="field">
              <span>Сметная стоимость (₸)</span>
              <input type="number" id="na-est-cost" value="500000000" min="0" />
            </label>
            <label class="field">
              <span>Стоимость экспертизы (₸)</span>
              <input type="number" id="na-contract-amt" value="1800000" min="0" />
            </label>
          </div>
          <label class="field">
            <span>Краткое описание объекта</span>
            <textarea id="na-desc" rows="2" placeholder="Основные технико-экономические показатели..."></textarea>
          </label>
          <div style="display:flex;justify-content:flex-end;gap:8px;margin-top:6px;">
            <button type="button" class="btn btn-outline" id="na-cancel">Отмена</button>
            <button type="submit" class="btn btn-primary">Зарегистрировать заявку</button>
          </div>
        </form>
      `
      );
      document.getElementById("na-cancel").addEventListener("click", closeModal);
      document.getElementById("new-app-form").addEventListener("submit", async (e) => {
        e.preventDefault();
        const payload = {
          title: document.getElementById("na-title").value.trim(),
          object_address: document.getElementById("na-address").value.trim(),
          region: document.getElementById("na-region").value.trim(),
          executor_id: Number(document.getElementById("na-executor").value),
          designer_name: document.getElementById("na-designer").value.trim(),
          designer_bin: document.getElementById("na-designer-bin").value.trim(),
          project_stage: document.getElementById("na-stage").value,
          estimated_cost: Number(document.getElementById("na-est-cost").value || 0),
          contract_amount: Number(document.getElementById("na-contract-amt").value || 0),
          description: document.getElementById("na-desc").value.trim(),
        };
        if (!isCustomer) {
          payload.customer_id = Number(document.getElementById("na-customer").value);
        }
        try {
          const res = await api("/api/applications", { method: "POST", body: JSON.stringify(payload) });
          closeModal();
          toast(`Создана заявка № ${res.application.application_number}`, "success");
          navigate("app_detail", { appId: res.application.id });
        } catch (err) {
          toast(err.message, "error");
        }
      });
    } catch (err) {
      toast(err.message, "error");
    }
  }

  // ==================== VIEW 3: APPLICATION DETAIL (FULL WORKFLOW) ====================
  async function renderApplicationDetail(appId) {
    const container = document.getElementById("view-container");
    container.innerHTML = `<div class="skel-block"><i class="skel w60"></i><i class="skel w90"></i><i class="skel w75"></i><i class="skel w40"></i></div>`;
    try {
      const data = await api(`/api/applications/${appId}`);
      const a = data.application;
      const comp = data.completeness;
      const role = state.user.role;
      const isExecSide = ["sys_admin", "org_admin", "group_lead", "signer", "expert"].includes(role);
      const isManager = ["sys_admin", "org_admin", "group_lead", "signer"].includes(role);

      // Шаги рабочего процесса (Заявка -> Договор -> В работе -> АВР/Завершено)
      const orderIdx = { application: 1, revision_required: 1, contract_signing: 2, in_progress: 3, avr_signing: 4, completed: 5 }[a.status] || 1;

      // Контекстный баннер следующего шага
      let bannerHtml = "";
      if (a.status === "application" && isManager) {
        bannerHtml = `
          <div class="action-banner">
            <div>
              <strong>Этап 1 - Проверка комплектности заявки № ${esc(a.application_number)}</strong>
              <div class="small muted">Загружено обязательных документов: ${comp.required_uploaded} из ${comp.required_total} (${comp.percent}%). При принятии автоматически сформируется Договор на подписание ЭЦП.</div>
            </div>
            <div style="display:flex;gap:8px;">
              <button class="btn btn-outline" id="btn-return-comp">Вернуть на доукомплектование</button>
              <button class="btn btn-success" id="btn-approve-comp">Принять и сформировать Договор</button>
            </div>
          </div>`;
      } else if (a.status === "revision_required") {
        bannerHtml = `
          <div class="action-banner warning">
            <div>
              <strong>Возвращено на доукомплектование</strong>
              <div class="small">${esc(a.completeness_comment || "Загрузите недостающие документы в чек-листе ниже.")}</div>
            </div>
            ${role === "customer" || role === "sys_admin" ? `<button class="btn btn-primary" id="btn-resubmit">Повторно направить заявку</button>` : ""}
          </div>`;
      } else if (a.status === "contract_signing") {
        bannerHtml = `
          <div class="action-banner warning">
            <div>
              <strong>Этап 2 - Подписание Договора средствами ЭЦП</strong>
              <div class="small muted">Договор сформирован автоматически. После подписания ЭЦП со стороны Исполнителя и Заказчика заявка автоматически перейдёт в статус «В процессе работы».</div>
            </div>
            <button class="btn btn-primary" id="btn-jump-ecp">Перейти к подписанию Договора →</button>
          </div>`;
      } else if (a.status === "in_progress") {
        bannerHtml = `
          <div class="action-banner">
            <div>
              <strong>Этап 3 - В процессе работы (Экспертное рассмотрение)</strong>
              <div class="small muted">Назначьте экспертов, отработайте замечания и сформируйте Экспертное заключение. После подписания заключения автоматически создастся АВР.</div>
            </div>
            ${isManager ? `<button class="btn btn-teal" id="btn-gen-conclusion">Сформировать Экспертное заключение</button>` : ""}
          </div>`;
      } else if (a.status === "avr_signing") {
        bannerHtml = `
          <div class="action-banner warning">
            <div>
              <strong>Этап 4 - Подписание Акта выполненных работ (АВР)</strong>
              <div class="small muted">Экспертное заключение подписано! Подпишите АВР с помощью ЭЦП со стороны Исполнителя и Заказчика для закрытия дела.</div>
            </div>
            <button class="btn btn-primary" id="btn-jump-ecp">Перейти к подписанию АВР →</button>
          </div>`;
      } else if (a.status === "completed") {
        bannerHtml = `
          <div class="action-banner success">
            <div>
              <strong>Дело № ${esc(a.application_number)} успешно завершено!</strong>
              <div class="small">Договор, Экспертное заключение и Акт выполненных работ (АВР) подписаны ЭЦП обеих сторон и зафиксированы в журнале.</div>
            </div>
            <button class="btn btn-outline" id="btn-jump-ecp">Просмотр подписанных документов</button>
          </div>`;
      }

      container.innerHTML = `
        <div class="page-header">
          <div>
            <div style="display:flex;align-items:center;gap:10px;flex-wrap:wrap;margin-bottom:6px;">
              <button class="btn btn-outline btn-sm" id="back-to-apps">← К списку</button>
              <span class="app-num-pill" style="font-size:0.98rem">${esc(a.application_number)}</span>
              ${stageBadge(a.status)}
              ${a.portal_project_id ? `<span class="badge badge-neutral">Портал ID: ${esc(a.portal_project_id)}</span>` : ""}
            </div>
            <h2>${esc(a.title)}</h2>
            <p>${esc(a.object_address)} · ${esc(a.project_stage)} · Стоимость услуг: <strong>${formatMoney(a.contract_amount)}</strong></p>
          </div>
        </div>

        <div class="pipeline-bar">
          <div class="pipeline-step ${orderIdx > 1 ? "done" : "active"}">
            <div class="pipeline-step-num">Шаг 1</div>
            <div class="pipeline-step-name">1. Заявка и документы</div>
            <div class="small muted">${orderIdx > 1 ? "Комплектность принята" : `Комплектность: ${comp.percent}%`}</div>
          </div>
          <div class="pipeline-step ${orderIdx > 2 ? "done" : orderIdx === 2 ? "active" : ""}">
            <div class="pipeline-step-num">Шаг 2</div>
            <div class="pipeline-step-name">2. Подписание договора</div>
            <div class="small muted">${orderIdx > 2 ? "Подписан ЭЦП обеих сторон" : "Ожидает подписи ЭЦП"}</div>
          </div>
          <div class="pipeline-step ${orderIdx > 3 ? "done" : orderIdx === 3 ? "active" : ""}">
            <div class="pipeline-step-num">Шаг 3</div>
            <div class="pipeline-step-name">3. В процессе работы</div>
            <div class="small muted">${orderIdx > 3 ? "Заключение подписано" : `Экспертов: ${data.assignments.length}, замечаний: ${data.remarks.length}`}</div>
          </div>
          <div class="pipeline-step ${orderIdx >= 5 ? "done" : orderIdx === 4 ? "active" : ""}">
            <div class="pipeline-step-num">Шаг 4</div>
            <div class="pipeline-step-name">4. АВР и завершение</div>
            <div class="small muted">${orderIdx >= 5 ? "АВР подписан ЭЦП" : "Акт выполненных работ"}</div>
          </div>
        </div>

        ${bannerHtml}

        <div class="grid-2" style="margin-bottom:14px;">
          <div class="card" style="margin-bottom:0">
            <div class="card-title" style="margin-bottom:8px">
              <span>Заказчик</span>
              <span class="badge ${a.customer_entity_type === "legal" ? "badge-ul" : "badge-fl"}">${a.customer_entity_type === "legal" ? "Юридическое лицо" : "Физическое лицо"}</span>
            </div>
            <div><strong>${esc(a.customer_name)}</strong></div>
            <div class="small muted">${a.customer_entity_type === "legal" ? "БИН" : "ИИН"}: <span class="mono">${esc(a.customer_iin_bin)}</span> · ${esc(a.customer_phone || "-")}</div>
            <div class="small muted">Банк: ${esc(a.customer_bank || "-")} · ИИК: <span class="mono">${esc(a.customer_iban || "-")}</span></div>
          </div>
          <div class="card" style="margin-bottom:0">
            <div class="card-title" style="margin-bottom:8px">
              <span>Исполнитель (Экспертная организация)</span>
              <span class="badge badge-done">${esc(a.executor_accreditation)}</span>
            </div>
            <div><strong>${esc(a.executor_name)}</strong></div>
            <div class="small muted">БИН: <span class="mono">${esc(a.executor_bin)}</span> · Руководитель: ${esc(a.executor_director)}</div>
            <div class="small muted">Проектировщик: ${esc(a.designer_name || "-")} ${a.designer_bin ? `(БИН ${esc(a.designer_bin)})` : ""}</div>
          </div>
        </div>

        <div class="tab-pills">
          <button class="tab-pill ${state.selectedAppTab === "docs" ? "active" : ""}" data-apptab="docs">${window.icon("file-text", 15)} Определённые документы (${data.documents.length})</button>
          <button class="tab-pill ${state.selectedAppTab === "ecp" ? "active" : ""}" data-apptab="ecp">${window.icon("pen-tool", 15)} Договор, Заключение и АВР (${data.generated_documents.length})</button>
          <button class="tab-pill ${state.selectedAppTab === "review" ? "active" : ""}" data-apptab="review">${window.icon("clipboard-list", 15)} Эксперты и замечания (${data.remarks.length})</button>
          <button class="tab-pill ${state.selectedAppTab === "chat" ? "active" : ""}" data-apptab="chat">${window.icon("messages-square", 15)} Чат (${data.chat_messages_count || 0})${data.chat_unread_count > 0 ? ` <span class="unread-pill">${data.chat_unread_count}</span>` : ""}</button>
          <button class="tab-pill ${state.selectedAppTab === "portal" ? "active" : ""}" data-apptab="portal">${window.icon("landmark", 15)} Обмен с гос. Порталом (${data.portal_events.length})</button>
        </div>

        <div id="app-tab-content"></div>
      `;

      document.getElementById("back-to-apps").addEventListener("click", () => navigate("applications"));
      container.querySelectorAll("[data-apptab]").forEach((btn) => {
        btn.addEventListener("click", () => {
          state.selectedAppTab = btn.dataset.apptab;
          renderApplicationDetail(appId);
        });
      });

      const jumpEcp = document.getElementById("btn-jump-ecp");
      if (jumpEcp) {
        jumpEcp.addEventListener("click", () => {
          state.selectedAppTab = "ecp";
          renderApplicationDetail(appId);
        });
      }

      const approveBtn = document.getElementById("btn-approve-comp");
      if (approveBtn) {
        approveBtn.addEventListener("click", async () => {
          try {
            const res = await api(`/api/applications/${appId}/completeness`, {
              method: "POST",
              body: JSON.stringify({ decision: "approve", comment: "Пакет документов проверен и принят." }),
            });
            toast(`Комплектность принята! Автоматически создан Договор ${res.contract.doc_number}`, "success");
            state.selectedAppTab = "ecp";
            renderApplicationDetail(appId);
          } catch (err) {
            toast(err.message, "error");
          }
        });
      }

      const returnBtn = document.getElementById("btn-return-comp");
      if (returnBtn) {
        returnBtn.addEventListener("click", () => {
          openModal(
            "Возврат заявки на доукомплектование",
            `<form id="ret-form" class="form-stack">
               <label class="field"><span>Укажите недостающие документы / причину возврата</span>
               <textarea id="ret-comment" rows="3" required placeholder="Отсутствует раздел КР и сметная документация..."></textarea></label>
               <button type="submit" class="btn btn-danger">Вернуть на доукомплектование</button>
             </form>`
          );
          document.getElementById("ret-form").addEventListener("submit", async (e) => {
            e.preventDefault();
            try {
              await api(`/api/applications/${appId}/completeness`, {
                method: "POST",
                body: JSON.stringify({ decision: "return", comment: document.getElementById("ret-comment").value }),
              });
              closeModal();
              toast("Заявка возвращена на доукомплектование, уведомление сформировано", "info");
              renderApplicationDetail(appId);
            } catch (err) {
              toast(err.message, "error");
            }
          });
        });
      }

      const resubmitBtn = document.getElementById("btn-resubmit");
      if (resubmitBtn) {
        resubmitBtn.addEventListener("click", async () => {
          try {
            await api(`/api/applications/${appId}/resubmit`, { method: "POST" });
            toast("Заявка повторно направлена на проверку комплектности", "success");
            renderApplicationDetail(appId);
          } catch (err) {
            toast(err.message, "error");
          }
        });
      }

      const genConcBtn = document.getElementById("btn-gen-conclusion");
      if (genConcBtn) {
        genConcBtn.addEventListener("click", async () => {
          try {
            const res = await api(`/api/applications/${appId}/generate-document`, {
              method: "POST",
              body: JSON.stringify({ doc_kind: "conclusion" }),
            });
            toast(`Сформировано Экспертное заключение ${res.document.doc_number}! Подпишите его ЭЦП.`, "success");
            state.selectedAppTab = "ecp";
            renderApplicationDetail(appId);
          } catch (err) {
            toast(err.message, "error");
          }
        });
      }

      const tabBox = document.getElementById("app-tab-content");
      clearPollTimer();
      if (state.selectedAppTab === "docs") {
        renderAppDocsTab(tabBox, data, role);
      } else if (state.selectedAppTab === "ecp") {
        renderAppEcpTab(tabBox, data, role, isManager);
      } else if (state.selectedAppTab === "review") {
        renderAppReviewTab(tabBox, data, role, isExecSide, isManager);
      } else if (state.selectedAppTab === "chat") {
        renderAppChatTab(tabBox, data);
      } else {
        renderAppPortalTab(tabBox, data, isManager);
      }
    } catch (err) {
      container.innerHTML = `<div class="card">Ошибка: ${esc(err.message)}</div>`;
    }
  }

  function renderAppDocsTab(tabBox, data, role) {
    const a = data.application;
    const comp = data.completeness;
    tabBox.innerHTML = `
      <div class="card">
        <div class="card-title">
          <span>Чек-лист определённых документов (Комплектность: ${comp.required_uploaded}/${comp.required_total} - ${comp.percent}%)</span>
          ${!isReadOnlyAppRole(role) ? `<button class="btn btn-primary btn-sm" id="btn-upload-doc">+ Загрузить документ</button>` : ""}
        </div>
        <div class="progress-track" style="margin-bottom:14px">
          <div class="progress-fill" style="width:${comp.percent}%"></div>
        </div>
        <div class="table-wrap">
          <table class="data-table">
            <thead>
              <tr><th>Код</th><th>Определённый документ</th><th>Статус</th><th>Последняя версия и SHA-256</th><th>Действие</th></tr>
            </thead>
            <tbody>
              ${data.checklist.map((item) => `
                <tr>
                  <td class="mono small">${esc(item.code)}</td>
                  <td>
                    <strong>${esc(state.lang === "kz" ? item.name_kz : item.name_ru)}</strong>
                    ${item.is_required ? `<span class="badge badge-rev" style="margin-left:6px">Обязательный</span>` : `<span class="badge badge-neutral" style="margin-left:6px">Доп.</span>`}
                    <div class="muted small">${esc(item.description || "")} (форматы: ${esc(item.allowed_formats)})</div>
                  </td>
                  <td>
                    ${item.is_uploaded ? `<span class="badge badge-done">Загружен (v${item.latest_version})</span>` : `<span class="badge badge-contract">Ожидается</span>`}
                  </td>
                  <td class="small">
                    ${item.latest_doc ? `
                      <div><strong>${esc(item.latest_doc.original_filename)}</strong> (${formatSize(item.latest_doc.file_size)})</div>
                      <div class="mono muted" style="font-size:0.74rem">SHA-256: ${esc(item.latest_doc.sha256_hash.slice(0, 20))}...</div>
                    ` : `<span class="muted">-</span>`}
                  </td>
                  <td>
                    <div style="display:flex;gap:6px;">
                      ${item.latest_doc ? `<a class="btn btn-outline btn-sm" href="/api/applications/${a.id}/documents/${item.latest_doc.id}/download?token=${encodeURIComponent(state.token)}">Скачать</a>` : ""}
                      ${!isReadOnlyAppRole(role) ? `<button class="btn btn-primary btn-sm" data-quick-upload="${item.id}">${item.is_uploaded ? "Новая версия" : "Загрузить"}</button>` : ""}
                    </div>
                  </td>
                </tr>
              `).join("")}
            </tbody>
          </table>
        </div>
      </div>

      <div class="card">
        <div class="card-title"><span>Полный реестр версий загруженных файлов (оригиналы неизменны - ТЗ п. 6)</span></div>
        <div class="table-wrap">
          <table class="data-table">
            <thead>
              <tr><th>Версия</th><th>Тип документа</th><th>Исходный файл</th><th>Автор и дата</th><th>SHA-256</th><th></th></tr>
            </thead>
            <tbody>
              ${data.documents.map((d) => `
                <tr>
                  <td><span class="badge badge-app">v${d.version}</span></td>
                  <td>${esc(d.doc_type_name)}</td>
                  <td><strong>${esc(d.original_filename)}</strong> <span class="muted small">(${formatSize(d.file_size)})</span></td>
                  <td class="small">${esc(d.uploaded_by_name)}<div class="muted">${formatDate(d.created_at)}</div></td>
                  <td class="mono small">${esc(d.sha256_hash.slice(0, 16))}...</td>
                  <td><a class="btn btn-outline btn-sm" href="/api/applications/${a.id}/documents/${d.id}/download?token=${encodeURIComponent(state.token)}">Скачать</a></td>
                </tr>
              `).join("") || `<tr><td colspan="6" class="muted">Файлы ещё не загружены</td></tr>`}
            </tbody>
          </table>
        </div>
      </div>
    `;

    function openUploadModal(preselectTypeId = null) {
      openModal(
        `Загрузка документа по заявке ${a.application_number}`,
        `
        <form id="doc-upload-form" class="form-stack">
          <label class="field">
            <span>Тип документа (из справочника определённых документов)</span>
            <select id="up-doc-type">
              ${data.checklist.map((dt) => `<option value="${dt.id}" ${Number(preselectTypeId) === dt.id ? "selected" : ""}>${esc(dt.name_ru)} (${dt.is_required ? "Обязательный" : "Доп."})</option>`).join("")}
              <option value="">- Произвольный дополнительный документ -</option>
            </select>
          </label>
          <label class="field">
            <span>Файл *</span>
            <input type="file" id="up-file" required />
          </label>
          <div class="form-row-2">
            <label class="field">
              <span>Классификация данных (ТЗ п. 6)</span>
              <select id="up-class">
                <option value="confidential">Конфиденциальные</option>
                <option value="internal">Внутренние</option>
                <option value="personal">Персональные</option>
                <option value="public">Общедоступные</option>
              </select>
            </label>
            <label class="field">
              <span>Примечание к версии</span>
              <input type="text" id="up-notes" placeholder="Исправлено по замечаниям..." />
            </label>
          </div>
          <button type="submit" class="btn btn-primary">Загрузить и рассчитать SHA-256</button>
        </form>
      `
      );
      document.getElementById("doc-upload-form").addEventListener("submit", async (e) => {
        e.preventDefault();
        const fileEl = document.getElementById("up-file");
        if (!fileEl.files.length) return;
        const fd = new FormData();
        fd.append("file", fileEl.files[0]);
        const dtVal = document.getElementById("up-doc-type").value;
        if (dtVal) fd.append("doc_type_id", dtVal);
        fd.append("classification", document.getElementById("up-class").value);
        fd.append("notes", document.getElementById("up-notes").value);
        try {
          const res = await api(`/api/applications/${a.id}/documents`, { method: "POST", body: fd });
          closeModal();
          toast(`Загружен файл ${res.document.original_filename} (v${res.document.version})`, "success");
          renderApplicationDetail(a.id);
        } catch (err) {
          toast(err.message, "error");
        }
      });
    }

    const upBtn = document.getElementById("btn-upload-doc");
    if (upBtn) upBtn.addEventListener("click", () => openUploadModal());
    tabBox.querySelectorAll("[data-quick-upload]").forEach((btn) => {
      btn.addEventListener("click", () => openUploadModal(btn.dataset.quickUpload));
    });
  }

  function renderAppEcpTab(tabBox, data, role, isManager) {
    const a = data.application;
    const kindLabels = {
      contract: "Договор на проведение КВЭ",
      conclusion: "Экспертное заключение",
      avr: "Акт выполненных работ (АВР)",
      notice_accept: "Уведомление о принятии",
      notice_return: "Уведомление о возврате",
    };

    const statusLabels = {
      draft: ["badge-neutral", "Черновик (не подписан)"],
      executor_signed: ["badge-contract", "Подписан Исполнителем · ждёт Заказчика"],
      customer_signed: ["badge-contract", "Подписан Заказчиком · ждёт Исполнителя"],
      fully_signed: ["badge-done", "Подписан ЭЦП (действителен)"],
      superseded: ["badge-neutral", "Заменён новой версией"],
    };

    tabBox.innerHTML = `
      <div class="card">
        <div class="card-title">
          <span>Автоматизация документов и подписание ЭЦП</span>
          ${isManager ? `
            <div style="display:flex;gap:6px;flex-wrap:wrap;">
              <button class="btn btn-outline btn-sm" data-gen-kind="contract">${window.icon("file-text", 14)} Сформировать Договор</button>
              <button class="btn btn-outline btn-sm" data-gen-kind="conclusion">${window.icon("file-check", 14)} Сформировать Заключение</button>
              <button class="btn btn-outline btn-sm" data-gen-kind="avr">${window.icon("file-text", 14)} Сформировать АВР</button>
            </div>
          ` : ""}
        </div>

        ${data.generated_documents.map((gd) => {
          const [stCls, stTxt] = statusLabels[gd.status] || ["badge-neutral", gd.status];
          const isSignableKind = ["contract", "avr", "conclusion"].includes(gd.doc_kind) && gd.status !== "superseded";
          const canSignCustomer = role === "customer" && ["contract", "avr"].includes(gd.doc_kind) && !gd.customer_signed;
          const canSignExec = isManager && !gd.executor_signed;
          const canSignNow = isSignableKind && (canSignCustomer || canSignExec);

          const needCustomerSig = ["contract", "avr"].includes(gd.doc_kind);
          const execSig = (gd.signatures || []).find((s) => s.party_role === "executor" || s.party_role === "signer");
          const custSig = (gd.signatures || []).find((s) => s.party_role === "customer");

          return `
            <div class="gen-doc-card">
              <div class="gen-doc-header">
                <div>
                  <div style="display:flex;align-items:center;gap:8px;flex-wrap:wrap;">
                    <span class="app-num-pill">${esc(gd.doc_number)}</span>
                    <strong>${esc(kindLabels[gd.doc_kind] || gd.title)}</strong>
                    <span class="badge ${stCls}">${esc(stTxt)}</span>
                    ${gd.is_locked ? `<span class="badge badge-neutral">${window.icon("lock", 12)} Защищён от изменений</span>` : ""}
                  </div>
                  <div class="muted small mono" style="margin-top:4px">
                    Версия v${gd.version} · Создан: ${formatDate(gd.created_at)} · SHA-256: ${esc(gd.sha256_hash.slice(0, 24))}...
                  </div>
                </div>
                <div style="display:flex;gap:6px;flex-wrap:wrap;">
                  <button class="btn btn-outline btn-sm" data-preview-gen="${gd.id}">${window.icon("eye", 14)} Просмотр / Печать</button>
                  <a class="btn btn-primary btn-sm" href="/api/generated-documents/${gd.id}/pdf?token=${encodeURIComponent(state.token)}">${window.icon("download", 14)} Скачать PDF</a>
                  <a class="btn btn-outline btn-sm" href="/api/generated-documents/${gd.id}/download?token=${encodeURIComponent(state.token)}">.DOCX</a>
                  ${["contract", "avr", "conclusion"].includes(gd.doc_kind) && (gd.signatures || []).length ? `<button class="btn btn-outline btn-sm" data-verify-gen="${gd.id}">${window.icon("shield-check", 14)} Проверить подписи</button>` : ""}
                  ${canSignNow ? `<button class="btn btn-primary btn-sm" data-sign-gen="${gd.id}">${window.icon("pen-tool", 14)} Подписать ЭЦП</button>` : ""}
                </div>
              </div>

              ${["contract", "avr", "conclusion"].includes(gd.doc_kind) ? `
                <div class="sig-grid">
                  ${execSig ? `
                    <div class="sig-stamp">
                      <strong>ЭЦП Исполнителя / Подписанта</strong>
                      <div>${esc(execSig.signer_name)} (ИИН ${esc(execSig.signer_iin)})</div>
                      <div class="muted">${esc(execSig.signer_org)} ${execSig.signer_bin ? `· БИН ${esc(execSig.signer_bin)}` : ""}</div>
                      <div class="mono muted" style="font-size:0.73rem">Серт. № ${esc(execSig.cert_serial)} · ${formatDate(execSig.signed_at)}</div>
                    </div>
                  ` : `
                    <div class="sig-stamp pending">
                      <strong>Ожидается ЭЦП Исполнителя</strong>
                      <div class="muted">${esc(a.executor_name)}</div>
                    </div>
                  `}

                  ${needCustomerSig ? (custSig ? `
                    <div class="sig-stamp">
                      <strong>ЭЦП Заказчика</strong>
                      <div>${esc(custSig.signer_name)} (ИИН ${esc(custSig.signer_iin)})</div>
                      <div class="muted">${esc(custSig.signer_org || "Физическое лицо")} ${custSig.signer_bin ? `· БИН ${esc(custSig.signer_bin)}` : ""}</div>
                      <div class="mono muted" style="font-size:0.73rem">Серт. № ${esc(custSig.cert_serial)} · ${formatDate(custSig.signed_at)}</div>
                    </div>
                  ` : `
                    <div class="sig-stamp pending">
                      <strong>Ожидается ЭЦП Заказчика</strong>
                      <div class="muted">${esc(a.customer_name)}</div>
                    </div>
                  `) : ""}
                </div>
              ` : ""}
            </div>
          `;
        }).join("") || `<div class="muted">Автоматизированные документы ещё не сформированы. Нажмите «Принять и сформировать Договор» или используйте кнопки выше.</div>`}
      </div>
    `;

    tabBox.querySelectorAll("[data-gen-kind]").forEach((btn) => {
      btn.addEventListener("click", async () => {
        try {
          const res = await api(`/api/applications/${a.id}/generate-document`, {
            method: "POST",
            body: JSON.stringify({ doc_kind: btn.dataset.genKind }),
          });
          toast(`Сформирован документ ${res.document.doc_number} (.docx)`, "success");
          renderApplicationDetail(a.id);
        } catch (err) {
          toast(err.message, "error");
        }
      });
    });

    tabBox.querySelectorAll("[data-preview-gen]").forEach((btn) => {
      btn.addEventListener("click", () => {
        const gd = data.generated_documents.find((x) => x.id === Number(btn.dataset.previewGen));
        if (!gd) return;
        openModal(
          `${gd.title} (${gd.doc_number})`,
          `
          <div class="doc-preview-pre">${esc(gd.rendered_text)}</div>
          <div style="margin-top:12px;display:flex;justify-content:space-between;align-items:center;flex-wrap:wrap;gap:8px;">
            <span class="mono small muted">SHA-256: ${esc(gd.sha256_hash)}</span>
            <div style="display:flex;gap:8px;">
              <a class="btn btn-primary btn-sm" href="/api/generated-documents/${gd.id}/pdf?token=${encodeURIComponent(state.token)}">${window.icon("download", 14)} Скачать PDF (қаз / рус)</a>
              <a class="btn btn-outline btn-sm" href="/api/generated-documents/${gd.id}/download?token=${encodeURIComponent(state.token)}">Word (.docx)</a>
            </div>
          </div>
          `
        );
      });
    });

    tabBox.querySelectorAll("[data-verify-gen]").forEach((btn) => {
      btn.addEventListener("click", async () => {
        try {
          const v = await api(`/api/applications/${a.id}/generated-documents/${btn.dataset.verifyGen}/verify`);
          openModal(`Проверка подписей: ${v.doc_number}`, `
            <div class="small">Содержимое документа: <b>${v.content_intact ? "не изменено" : "ИЗМЕНЕНО"}</b></div>
            <div class="mono small muted">SHA-256: ${esc(v.actual_sha256)}</div>
            ${v.signatures.map((s) => `
              <div class="sig-stamp ${s.valid ? "" : "pending"}" style="margin-top:8px">
                <strong>${s.valid ? "Подпись верна" : "Подпись недействительна"}</strong> - ${esc(s.signer_name)} (ИИН ${esc(s.signer_iin)})
                <div class="muted small">${esc(s.reason)}</div>
                <div class="mono muted" style="font-size:0.73rem">Серт. № ${esc(s.cert_serial)}${s.cert_not_after ? ` · действует ${esc(s.cert_not_before)} - ${esc(s.cert_not_after)}` : ""}</div>
              </div>`).join("")}`);
        } catch (err) {
          toast(err.message, "error");
        }
      });
    });

    tabBox.querySelectorAll("[data-sign-gen]").forEach((btn) => {
      btn.addEventListener("click", () => {
        const gd = data.generated_documents.find((x) => x.id === Number(btn.dataset.signGen));
        if (!gd) return;
        openModal(
          `Подписание ЭЦП: ${gd.doc_number}`,
          `
          <form id="sign-ecp-form" class="form-stack">
            <div style="background:#eff6ff;border:1px solid #bfdbfe;padding:12px;border-radius:8px;font-size:0.86rem;">
              <div><strong>Документ:</strong> ${esc(gd.title)} (${esc(gd.doc_number)})</div>
              <div><strong>Подписант:</strong> ${esc(state.user.full_name)} (${state.user.entity_type === "legal" ? `ЮЛ БИН ${esc(state.user.org_bin)}` : `ФЛ ИИН ${esc(state.user.iin)}`})</div>
              <div class="mono small muted">Хеш SHA-256: ${esc(gd.sha256_hash)}</div>
            </div>
            <label class="field">
              <span>Пароль ключа ЭЦП *</span>
              <input type="password" id="sign-pass" required placeholder="Пароль вашего .p12 (у тестовых ключей: 123456)" />
            </label>
            <div class="field">
              <span>Или загрузите другой файл ключа .p12 / .pfx (необязательно)</span>
              <div class="file-clear-wrap">
                <input type="file" id="sign-p12-file" accept=".p12,.pfx" />
                <button type="button" class="file-clear hidden" id="sign-p12-clear" title="Убрать файл" aria-label="Убрать файл">&times;</button>
              </div>
            </div>
            <p class="muted small">После подписания ЭЦП документ блокируется от скрытых изменений (ТЗ п. 5.4), а штамп подписи автоматически встраивается в .docx файл.</p>
            <div style="display:flex;justify-content:flex-end;gap:8px;">
              <button type="button" class="btn btn-outline" id="sign-cancel">Отмена</button>
              <button type="submit" class="btn btn-primary">${window.icon("pen-tool", 14)} Подписать ЭЦП</button>
            </div>
          </form>
          `
        );
        document.getElementById("sign-cancel").addEventListener("click", closeModal);
        const signFileInput = document.getElementById("sign-p12-file");
        const signClearBtn = document.getElementById("sign-p12-clear");
        signFileInput.addEventListener("change", () => {
          signClearBtn.classList.toggle("hidden", !signFileInput.files.length);
        });
        signClearBtn.addEventListener("click", () => {
          signFileInput.value = "";
          signClearBtn.classList.add("hidden");
        });
        document.getElementById("sign-ecp-form").addEventListener("submit", async (e) => {
          e.preventDefault();
          const fd = new FormData();
          fd.append("password", document.getElementById("sign-pass").value);
          const f = document.getElementById("sign-p12-file").files[0];
          if (f) fd.append("p12_file", f);
          try {
            const res = await api(`/api/applications/${a.id}/generated-documents/${gd.id}/sign`, {
              method: "POST",
              body: fd,
            });
            closeModal();
            let msg = `Документ ${gd.doc_number} успешно подписан ЭЦП!`;
            if (res.auto_created_avr) {
              msg += ` Автоматически сформирован АВР ${res.auto_created_avr.doc_number}!`;
            }
            toast(msg, "success");
            renderApplicationDetail(a.id);
          } catch (err) {
            toast(err.message, "error");
          }
        });
      });
    });
  }

  function renderAppReviewTab(tabBox, data, role, isExecSide, isManager) {
    const a = data.application;
    tabBox.innerHTML = `
      <div class="card">
        <div class="card-title">
          <span>Экспертная группа по разделам (контроль аттестатов и конфликта интересов - ТЗ п. 5.2)</span>
          ${isManager ? `<button class="btn btn-primary btn-sm" id="btn-assign-expert">+ Назначить эксперта</button>` : ""}
        </div>
        <div class="table-wrap">
          <table class="data-table">
            <thead>
              <tr><th>Раздел</th><th>Эксперт</th><th>Аттестат</th><th>Срок</th><th>Проверки ИБ/КИ</th></tr>
            </thead>
            <tbody>
              ${data.assignments.map((ex) => `
                <tr>
                  <td><strong>${esc(ex.section_code)}</strong> - ${esc(ex.section_name)}</td>
                  <td>${esc(ex.expert_name)} <div class="muted small mono">ИИН ${esc(ex.expert_iin)}</div></td>
                  <td class="small">${esc(ex.attestation_no || "-")} (до ${esc(ex.attestation_valid_until || "-")})</td>
                  <td>${esc(ex.due_date)}</td>
                  <td><span class="badge badge-done">Аттестат и КИ проверены</span></td>
                </tr>
              `).join("") || `<tr><td colspan="5" class="muted">Эксперты по разделам пока не назначены</td></tr>`}
            </tbody>
          </table>
        </div>
      </div>

      <div class="card">
        <div class="card-title">
          <span>Экспертные замечания и история переписки (ТЗ п. 5.3)</span>
          ${isExecSide ? `<button class="btn btn-primary btn-sm" id="btn-add-remark">+ Добавить замечание</button>` : ""}
        </div>
        ${data.remarks.map((r) => `
          <div class="remark-card">
            <div style="display:flex;justify-content:space-between;align-items:flex-start;gap:10px;flex-wrap:wrap;">
              <div>
                <strong>${esc(r.section_name)}</strong>
                <span class="badge badge-neutral" style="margin-left:6px">${esc(r.category)}</span>
                ${remarkBadge(r.status)}
                <div class="muted small" style="margin-top:3px">
                  Нормативное основание: <strong>${esc(r.normative_basis || "-")}</strong>
                  ${r.sheet_node ? ` · Лист/узел: ${esc(r.sheet_node)}` : ""}
                  · Срок ответа: ${esc(r.due_date)}
                </div>
              </div>
              <div style="display:flex;gap:6px;">
                ${(role === "customer" || role === "sys_admin") && ["sent", "rejected"].includes(r.status) ? `<button class="btn btn-primary btn-sm" data-resp-rem="${r.id}">Ответить на замечание</button>` : ""}
                ${isExecSide && !["closed"].includes(r.status) ? `
                  <button class="btn btn-success btn-sm" data-status-rem="${r.id}" data-new-st="closed">Принять и закрыть</button>
                  <button class="btn btn-outline btn-sm" data-status-rem="${r.id}" data-new-st="rejected">Отклонить ответ</button>
                ` : ""}
              </div>
            </div>
            <div style="margin-top:8px">${esc(r.summary)}</div>
            <div class="remark-history">
              ${(r.history || []).map((h) => `
                <div class="remark-hist-item">
                  <strong>${esc(h.actor_name)}</strong> <span class="muted">(${formatDate(h.created_at)})</span>: ${esc(h.message)}
                </div>
              `).join("")}
            </div>
          </div>
        `).join("") || `<div class="muted">Замечаний по проекту нет</div>`}
      </div>
    `;

    const assignBtn = document.getElementById("btn-assign-expert");
    if (assignBtn) {
      assignBtn.addEventListener("click", () => {
        openModal(
          "Назначение эксперта по разделу",
          `
          <form id="assign-exp-form" class="form-stack">
            <label class="field">
              <span>Эксперт организации</span>
              <select id="ae-expert" required>
                ${data.org_experts.map((ex) => `<option value="${ex.id}">${esc(ex.full_name)} - ${esc(ex.expert_sections || ex.position)} (Атт. до ${esc(ex.attestation_valid_until || "-")})</option>`).join("")}
              </select>
            </label>
            <div class="form-row-2">
              <label class="field"><span>Код раздела</span><input id="ae-code" value="АР" required /></label>
              <label class="field"><span>Наименование раздела</span><input id="ae-name" value="Архитектурные решения" required /></label>
            </div>
            <label class="field"><span>Основание назначения</span><input id="ae-basis" value="Распоряжение руководителя экспертной группы" /></label>
            <button type="submit" class="btn btn-primary">Проверить КИ и назначить</button>
          </form>
        `
        );
        document.getElementById("assign-exp-form").addEventListener("submit", async (e) => {
          e.preventDefault();
          try {
            await api(`/api/applications/${a.id}/experts`, {
              method: "POST",
              body: JSON.stringify({
                expert_id: Number(document.getElementById("ae-expert").value),
                section_code: document.getElementById("ae-code").value,
                section_name: document.getElementById("ae-name").value,
                basis: document.getElementById("ae-basis").value,
              }),
            });
            closeModal();
            toast("Эксперт назначен, конфликт интересов не выявлен", "success");
            renderApplicationDetail(a.id);
          } catch (err) {
            toast(err.message, "error");
          }
        });
      });
    }

    const addRemBtn = document.getElementById("btn-add-remark");
    if (addRemBtn) {
      addRemBtn.addEventListener("click", () => {
        openModal(
          "Новое экспертное замечание",
          `
          <form id="add-rem-form" class="form-stack">
            <div class="form-row-2">
              <label class="field"><span>Раздел</span><input id="rm-section" value="Архитектурные решения (АР)" required /></label>
              <label class="field"><span>Категория</span>
                <select id="rm-cat">
                  <option>Критическое</option>
                  <option selected>Нормативное несоответствие</option>
                  <option>Техническое</option>
                  <option>Редакционное</option>
                </select>
              </label>
            </div>
            <div class="form-row-2">
              <label class="field"><span>Нормативное основание (СН РК / СП РК)</span><input id="rm-norm" placeholder="СН РК 3.02-01-2023 п. 4.2" /></label>
              <label class="field"><span>Лист / узел</span><input id="rm-sheet" placeholder="Лист АР-05, ось Б-3" /></label>
            </div>
            <label class="field"><span>Привязка к файлу</span>
              <select id="rm-doc">
                <option value="">- Без привязки -</option>
                ${data.documents.map((d) => `<option value="${d.id}">${esc(d.original_filename)} (v${d.version})</option>`).join("")}
              </select>
            </label>
            <label class="field"><span>Суть замечания *</span><textarea id="rm-summary" rows="3" required></textarea></label>
            <button type="submit" class="btn btn-primary">Направить замечание заказчику</button>
          </form>
        `
        );
        document.getElementById("add-rem-form").addEventListener("submit", async (e) => {
          e.preventDefault();
          const docId = document.getElementById("rm-doc").value;
          try {
            await api(`/api/applications/${a.id}/remarks`, {
              method: "POST",
              body: JSON.stringify({
                section_name: document.getElementById("rm-section").value,
                category: document.getElementById("rm-cat").value,
                normative_basis: document.getElementById("rm-norm").value,
                sheet_node: document.getElementById("rm-sheet").value,
                document_id: docId ? Number(docId) : null,
                summary: document.getElementById("rm-summary").value,
                status: "sent",
              }),
            });
            closeModal();
            toast("Замечание направлено заказчику", "success");
            renderApplicationDetail(a.id);
          } catch (err) {
            toast(err.message, "error");
          }
        });
      });
    }

    tabBox.querySelectorAll("[data-resp-rem]").forEach((btn) => {
      btn.addEventListener("click", () => {
        const rid = Number(btn.dataset.respRem);
        openModal(
          "Ответ заказчика / проектировщика на замечание",
          `<form id="resp-rem-form" class="form-stack">
             <label class="field"><span>Текст ответа / описание внесённых исправлений *</span>
             <textarea id="rr-msg" rows="3" required placeholder="Замечание устранено, загружена обновлённая версия чертежа..."></textarea></label>
             <button type="submit" class="btn btn-primary">Отправить ответ эксперту</button>
           </form>`
        );
        document.getElementById("resp-rem-form").addEventListener("submit", async (e) => {
          e.preventDefault();
          try {
            await api(`/api/applications/${a.id}/remarks/${rid}/respond`, {
              method: "POST",
              body: JSON.stringify({ message: document.getElementById("rr-msg").value }),
            });
            closeModal();
            toast("Ответ зафиксирован в неизменяемой истории замечания", "success");
            renderApplicationDetail(a.id);
          } catch (err) {
            toast(err.message, "error");
          }
        });
      });
    });

    tabBox.querySelectorAll("[data-status-rem]").forEach((btn) => {
      btn.addEventListener("click", async () => {
        const rid = Number(btn.dataset.statusRem);
        const st = btn.dataset.newSt;
        try {
          await api(`/api/applications/${a.id}/remarks/${rid}/status`, {
            method: "POST",
            body: JSON.stringify({ status: st, message: st === "closed" ? "Исправление подтверждено экспертом, замечание закрыто." : "Требуется дополнительная доработка." }),
          });
          toast("Статус замечания обновлён", "success");
          renderApplicationDetail(a.id);
        } catch (err) {
          toast(err.message, "error");
        }
      });
    });
  }

  function renderAppPortalTab(tabBox, data, isManager) {
    tabBox.innerHTML = `
      <div class="card">
        <div class="card-title"><span>Очередь контролируемого обмена с гос. Порталом (ТЗ п. 5.5)</span></div>
        <div class="table-wrap">
          <table class="data-table">
            <thead>
              <tr><th>Корреляционный ID</th><th>Событие</th><th>Статус</th><th>Квитанция Портала</th><th>Время</th><th></th></tr>
            </thead>
            <tbody>
              ${data.portal_events.map((p) => `
                <tr>
                  <td class="mono small">${esc(p.correlation_id)}</td>
                  <td><strong>${esc(p.event_type)}</strong></td>
                  <td><span class="badge ${p.status === "delivered" ? "badge-done" : "badge-contract"}">${esc(p.status)}</span></td>
                  <td class="mono small">${esc(p.receipt_number || "-")}</td>
                  <td class="small">${formatDate(p.sent_at || p.created_at)}</td>
                  <td>${p.status !== "delivered" && isManager ? `<button class="btn btn-primary btn-sm" data-dispatch-p="${p.id}">Отправить в Портал</button>` : ""}</td>
                </tr>
              `).join("") || `<tr><td colspan="6" class="muted">Событий обмена пока нет</td></tr>`}
            </tbody>
          </table>
        </div>
      </div>
    `;
    tabBox.querySelectorAll("[data-dispatch-p]").forEach((btn) => {
      btn.addEventListener("click", async () => {
        try {
          const res = await api(`/api/portal-outbox/${btn.dataset.dispatchP}/dispatch`, { method: "POST" });
          toast(`Доставлено в гос. Портал! Квитанция: ${res.item.receipt_number}`, "success");
          renderApplicationDetail(data.application.id);
        } catch (err) {
          toast(err.message, "error");
        }
      });
    });
  }

  // ==================== VIEW 4: GLOBAL SEARCH ENGINE ====================
  async function renderSearchPage() {
    const container = document.getElementById("view-container");
    container.innerHTML = `
      <div class="page-header">
        <div>
          <h2>${t("nav_search")}</h2>
          <p>Единый полнотекстовый поиск по номерам заявок, объектам, заказчикам, исполнителям, документам (SHA-256) и замечаниям</p>
        </div>
      </div>

      <div class="card">
        <form id="search-page-form" class="filter-bar">
          <input type="text" id="sp-input" value="${esc(state.searchQuery)}" placeholder="Введите № заявки (КВЭ-2026-00001), ИИН/БИН, название объекта, договора, АВР..." style="flex:1;min-width:260px;padding:10px 12px;border:1px solid #cbd5e1;border-radius:8px;font-size:0.92rem;" />
          <select id="sp-status" style="padding:10px;border:1px solid #cbd5e1;border-radius:8px;">
            <option value="all">Все этапы</option>
            <option value="application">Заявка</option>
            <option value="contract_signing">Подписание договора</option>
            <option value="in_progress">В процессе работы</option>
            <option value="avr_signing">Подписание АВР</option>
            <option value="completed">Завершено</option>
          </select>
          <button type="submit" class="btn btn-primary">Найти</button>
        </form>
        <div id="sp-scope-tabs" class="tab-pills" style="margin-bottom:0"></div>
      </div>

      <div id="sp-results"></div>
    `;

    async function executeSearch() {
      const q = document.getElementById("sp-input").value.trim();
      const status = document.getElementById("sp-status").value;
      state.searchQuery = q;
      const qs = new URLSearchParams({ q, scope: state.searchScope, status });
      const resBox = document.getElementById("sp-results");
      resBox.innerHTML = `<div class="muted">Выполняется поиск...</div>`;
      try {
        const data = await api(`/api/search?${qs.toString()}`);
        const c = data.counts;
        const scopes = [
          ["all", `Всё (${data.total})`],
          ["applications", `Заявки (${c.applications})`],
          ["customers", `Заказчики (${c.customers})`],
          ["executors", `Исполнители (${c.executors})`],
          ["documents", `Документы (${c.documents})`],
          ["remarks", `Замечания (${c.remarks})`],
        ];
        const tabsEl = document.getElementById("sp-scope-tabs");
        tabsEl.innerHTML = scopes
          .map(([sc, lbl]) => `<button type="button" class="tab-pill ${state.searchScope === sc ? "active" : ""}" data-sc="${sc}">${lbl}</button>`)
          .join("");
        tabsEl.querySelectorAll("[data-sc]").forEach((b) => {
          b.addEventListener("click", () => {
            state.searchScope = b.dataset.sc;
            executeSearch();
          });
        });

        let html = "";
        if (data.applications.length) {
          html += `
            <div class="card">
              <div class="card-title"><span>Заявки (${data.applications.length})</span></div>
              <table class="data-table">
                <thead><tr><th>Индив. №</th><th>Объект</th><th>Заказчик / Исполнитель</th><th>Этап</th></tr></thead>
                <tbody>
                  ${data.applications.map((a) => `
                    <tr class="clickable" data-open-app="${a.id}">
                      <td><span class="app-num-pill">${esc(a.application_number)}</span></td>
                      <td><strong>${esc(a.title)}</strong><div class="muted small">${esc(a.object_address)}</div></td>
                      <td class="small">${esc(a.customer_name)} → ${esc(a.executor_name)}</td>
                      <td>${stageBadge(a.status)}</td>
                    </tr>`).join("")}
                </tbody>
              </table>
            </div>`;
        }
        if (data.customers.length) {
          html += `
            <div class="card">
              <div class="card-title"><span>База заказчиков (${data.customers.length})</span></div>
              <table class="data-table">
                <thead><tr><th>Тип</th><th>Заказчик</th><th>ИИН / БИН</th><th>Регион и контакты</th></tr></thead>
                <tbody>
                  ${data.customers.map((x) => `
                    <tr>
                      <td><span class="badge ${x.entity_type === "legal" ? "badge-ul" : "badge-fl"}">${x.entity_type === "legal" ? "ЮЛ" : "ФЛ"}</span></td>
                      <td><strong>${esc(x.name)}</strong></td>
                      <td class="mono">${esc(x.iin_bin)}</td>
                      <td class="small">${esc(x.region)} · ${esc(x.phone || "-")} · ${esc(x.email || "-")}</td>
                    </tr>`).join("")}
                </tbody>
              </table>
            </div>`;
        }
        if (data.executors.length) {
          html += `
            <div class="card">
              <div class="card-title"><span>База исполнителей (${data.executors.length})</span></div>
              <table class="data-table">
                <thead><tr><th>Экспертная организация</th><th>БИН / Аккредитация</th><th>Специализации</th></tr></thead>
                <tbody>
                  ${data.executors.map((x) => `
                    <tr>
                      <td><strong>${esc(x.name)}</strong><div class="muted small">${esc(x.region)}</div></td>
                      <td class="mono small">БИН ${esc(x.bin)}<div>${esc(x.accreditation_no)}</div></td>
                      <td class="small">${esc(x.specializations)}</td>
                    </tr>`).join("")}
                </tbody>
              </table>
            </div>`;
        }
        if (data.documents.length) {
          html += `
            <div class="card">
              <div class="card-title"><span>Документы (${data.documents.length})</span></div>
              <table class="data-table">
                <thead><tr><th>Заявка</th><th>Документ</th><th>Номер / Файл</th><th>SHA-256</th></tr></thead>
                <tbody>
                  ${data.documents.map((d) => `
                    <tr class="clickable" data-open-app="${d.application_id}">
                      <td><span class="app-num-pill">${esc(d.application_number)}</span></td>
                      <td><strong>${esc(d.title)}</strong> <span class="badge badge-neutral">${d.source === "generated" ? "Автодокумент" : "Файл ПСД"}</span></td>
                      <td class="small">${esc(d.subtitle)} (v${d.version})</td>
                      <td class="mono small">${esc((d.sha256_hash || "").slice(0, 16))}...</td>
                    </tr>`).join("")}
                </tbody>
              </table>
            </div>`;
        }
        if (data.remarks.length) {
          html += `
            <div class="card">
              <div class="card-title"><span>Замечания экспертов (${data.remarks.length})</span></div>
              <table class="data-table">
                <thead><tr><th>Заявка</th><th>Раздел и норма</th><th>Текст замечания</th><th>Статус</th></tr></thead>
                <tbody>
                  ${data.remarks.map((r) => `
                    <tr class="clickable" data-open-app="${r.application_id}">
                      <td><span class="app-num-pill">${esc(r.application_number)}</span></td>
                      <td class="small"><strong>${esc(r.section_name)}</strong><div class="muted">${esc(r.normative_basis)}</div></td>
                      <td class="small">${esc(r.summary)}</td>
                      <td>${remarkBadge(r.status)}</td>
                    </tr>`).join("")}
                </tbody>
              </table>
            </div>`;
        }
        resBox.innerHTML = html || `<div class="card muted">По запросу «${esc(q)}» ничего не найдено.</div>`;
        resBox.querySelectorAll("[data-open-app]").forEach((tr) => {
          tr.addEventListener("click", () => navigate("app_detail", { appId: Number(tr.dataset.openApp) }));
        });
      } catch (err) {
        resBox.innerHTML = `<div class="card">Ошибка поиска: ${esc(err.message)}</div>`;
      }
    }

    document.getElementById("search-page-form").addEventListener("submit", (e) => {
      e.preventDefault();
      executeSearch();
    });
    executeSearch();
  }

  // ==================== VIEW 5: CUSTOMERS DATABASE (SEPARATE DB) ====================
  async function renderCustomersPage() {
    const container = document.getElementById("view-container");
    const canAdd = ["sys_admin", "org_admin", "group_lead", "signer"].includes(state.user.role);
    container.innerHTML = `
      <div class="page-header">
        <div>
          <h2>${t("nav_customers")}</h2>
          <p>Отдельная база данных заказчиков (Физические лица с ИИН и Юридические лица с БИН и реквизитами)</p>
        </div>
        ${canAdd ? `<button class="btn btn-primary" id="btn-add-cust">+ Добавить заказчика</button>` : ""}
      </div>
      <div class="card">
        <div class="filter-bar">
          <input type="text" id="cust-q" placeholder="Поиск по ФИО, наименованию, ИИН/БИН..." style="flex:1;padding:8px 11px;border:1px solid #cbd5e1;border-radius:8px;" />
          <select id="cust-type" style="padding:8px 11px;border:1px solid #cbd5e1;border-radius:8px;">
            <option value="">Все (ФЛ и ЮЛ)</option>
            <option value="legal">Юридические лица (БИН)</option>
            <option value="individual">Физические лица (ИИН)</option>
          </select>
          <button class="btn btn-outline" id="cust-filter-btn">Применить</button>
        </div>
        <div id="cust-table-box"></div>
      </div>
    `;

    async function loadCustomers() {
      const qs = new URLSearchParams();
      const q = document.getElementById("cust-q").value.trim();
      const et = document.getElementById("cust-type").value;
      if (q) qs.set("q", q);
      if (et) qs.set("entity_type", et);
      const data = await api(`/api/customers?${qs.toString()}`);
      const box = document.getElementById("cust-table-box");
      box.innerHTML = `
        <div class="table-wrap">
          <table class="data-table">
            <thead>
              <tr><th>Тип</th><th>Заказчик</th><th>ИИН / БИН</th><th>Контакты и адрес</th><th>Банковские реквизиты</th><th>Заявки</th></tr>
            </thead>
            <tbody>
              ${data.items.map((c) => `
                <tr class="clickable" data-cust-id="${c.id}">
                  <td><span class="badge ${c.entity_type === "legal" ? "badge-ul" : "badge-fl"}">${c.entity_type === "legal" ? "Юр. лицо" : "Физ. лицо"}</span></td>
                  <td><strong>${esc(c.name)}</strong>${c.director_name ? `<div class="muted small">Рук.: ${esc(c.director_name)}</div>` : ""}</td>
                  <td class="mono">${esc(c.iin_bin)}</td>
                  <td class="small">${esc(c.region)}<div>${esc(c.phone || "-")} · ${esc(c.email || "-")}</div></td>
                  <td class="small">${esc(c.bank_name || "-")}<div class="mono muted">${esc(c.iban || "-")}</div></td>
                  <td><strong>${c.applications_count}</strong> <span class="muted small">(зав.: ${c.completed_count})</span></td>
                </tr>
              `).join("") || `<tr><td colspan="6" class="muted">Записей не найдено</td></tr>`}
            </tbody>
          </table>
        </div>
      `;
      box.querySelectorAll("[data-cust-id]").forEach((tr) => {
        tr.addEventListener("click", async () => {
          const det = await api(`/api/customers/${tr.dataset.custId}`);
          const c = det.customer;
          openModal(
            `Карточка заказчика: ${c.name}`,
            `
            <div class="form-stack">
              <div><span class="badge ${c.entity_type === "legal" ? "badge-ul" : "badge-fl"}">${c.entity_type === "legal" ? "Юридическое лицо" : "Физическое лицо"}</span></div>
              <div class="small"><strong>${c.entity_type === "legal" ? "БИН" : "ИИН"}:</strong> <span class="mono">${esc(c.iin_bin)}</span></div>
              <div class="small"><strong>Адрес:</strong> ${esc(c.address || c.region)}</div>
              <div class="small"><strong>Контакты:</strong> ${esc(c.phone || "-")} · ${esc(c.email || "-")}</div>
              <div class="small"><strong>Реквизиты (для договоров и АВР):</strong> ${esc(c.bank_name || "-")}, ИИК ${esc(c.iban || "-")}, БИК ${esc(c.bik || "-")}</div>
              <hr style="border:none;border-top:1px solid var(--border);margin:6px 0;" />
              <strong>История заявок (${det.applications.length}):</strong>
              ${det.applications.map((a) => `
                <div style="display:flex;justify-content:space-between;align-items:center;padding:6px 0;border-bottom:1px solid #f1f5f9;">
                  <div><span class="app-num-pill">${esc(a.application_number)}</span> ${esc(a.title)}</div>
                  ${stageBadge(a.status)}
                </div>`).join("") || `<div class="muted small">Заявок пока нет</div>`}
            </div>
            `
          );
        });
      });
    }

    document.getElementById("cust-filter-btn").addEventListener("click", loadCustomers);
    const addBtn = document.getElementById("btn-add-cust");
    if (addBtn) {
      addBtn.addEventListener("click", () => {
        openModal(
          "Добавить заказчика в базу данных",
          `
          <form id="add-cust-form" class="form-stack">
            <div class="form-row-2">
              <label class="field"><span>Тип лица</span>
                <select id="ac-type"><option value="legal">Юридическое лицо (БИН)</option><option value="individual">Физическое лицо (ИИН)</option></select>
              </label>
              <label class="field"><span>ИИН / БИН (12 цифр) *</span><input id="ac-iin" maxlength="12" pattern="\\d{12}" required /></label>
            </div>
            <label class="field"><span>Наименование организации или ФИО *</span><input id="ac-name" required /></label>
            <div class="form-row-2">
              <label class="field"><span>ФИО руководителя (для ЮЛ)</span><input id="ac-dir" /></label>
              <label class="field"><span>Регион</span><input id="ac-reg" value="г. Астана" /></label>
            </div>
            <div class="form-row-2">
              <label class="field"><span>Телефон</span><input id="ac-phone" /></label>
              <label class="field"><span>Email</span><input id="ac-email" /></label>
            </div>
            <div class="form-row-2">
              <label class="field"><span>Банк</span><input id="ac-bank" placeholder="АО «Народный Банк Казахстана»" /></label>
              <label class="field"><span>ИИК (IBAN)</span><input id="ac-iban" placeholder="KZ..." /></label>
            </div>
            <button type="submit" class="btn btn-primary">Сохранить в базу заказчиков</button>
          </form>
        `
        );
        document.getElementById("add-cust-form").addEventListener("submit", async (e) => {
          e.preventDefault();
          try {
            await api("/api/customers", {
              method: "POST",
              body: JSON.stringify({
                entity_type: document.getElementById("ac-type").value,
                iin_bin: document.getElementById("ac-iin").value.trim(),
                name: document.getElementById("ac-name").value.trim(),
                director_name: document.getElementById("ac-dir").value.trim(),
                region: document.getElementById("ac-reg").value.trim(),
                phone: document.getElementById("ac-phone").value.trim(),
                email: document.getElementById("ac-email").value.trim(),
                bank_name: document.getElementById("ac-bank").value.trim(),
                iban: document.getElementById("ac-iban").value.trim(),
              }),
            });
            closeModal();
            toast("Заказчик добавлен в базу данных заказчиков", "success");
            loadCustomers();
          } catch (err) {
            toast(err.message, "error");
          }
        });
      });
    }
    loadCustomers();
  }

  // ==================== VIEW 6: EXECUTORS DATABASE (SEPARATE DB) ====================
  async function renderExecutorsPage() {
    const container = document.getElementById("view-container");
    const canAdd = ["sys_admin", "org_admin"].includes(state.user.role);
    container.innerHTML = `
      <div class="page-header">
        <div>
          <h2>${t("nav_executors")}</h2>
          <p>Отдельная база данных аккредитованных экспертных организаций (исполнителей) и аттестованных экспертов</p>
        </div>
        ${canAdd ? `<button class="btn btn-primary" id="btn-add-exec">+ Добавить исполнителя</button>` : ""}
      </div>
      <div class="card">
        <div class="filter-bar">
          <input type="text" id="exec-q" placeholder="Поиск по наименованию, БИН, аккредитации, специализации..." style="flex:1;padding:8px 11px;border:1px solid #cbd5e1;border-radius:8px;" />
          <button class="btn btn-outline" id="exec-filter-btn">Найти</button>
        </div>
        <div id="exec-table-box"></div>
      </div>
    `;

    async function loadExecutors() {
      const q = document.getElementById("exec-q").value.trim();
      const qs = q ? `?q=${encodeURIComponent(q)}` : "";
      const data = await api(`/api/executors${qs}`);
      const box = document.getElementById("exec-table-box");
      box.innerHTML = `
        <div class="table-wrap">
          <table class="data-table">
            <thead>
              <tr><th>Экспертная организация</th><th>БИН и аккредитация</th><th>Специализации</th><th>Эксперты</th><th>Дела</th></tr>
            </thead>
            <tbody>
              ${data.items.map((e) => `
                <tr class="clickable" data-exec-id="${e.id}">
                  <td><strong>${esc(e.name)}</strong><div class="muted small">${esc(e.region)} · Рук.: ${esc(e.director_name)}</div></td>
                  <td class="small">
                    <div class="mono">БИН: ${esc(e.bin)}</div>
                    <span class="badge badge-done">${esc(e.accreditation_no)}</span>
                    <div class="muted">до ${esc(e.accreditation_valid_until)}</div>
                  </td>
                  <td class="small">${esc(e.specializations)}</td>
                  <td><strong>${e.experts_count}</strong> аттест.</td>
                  <td><strong>${e.applications_count}</strong> <span class="muted small">(зав.: ${e.completed_count})</span></td>
                </tr>
              `).join("")}
            </tbody>
          </table>
        </div>
      `;

      box.querySelectorAll("[data-exec-id]").forEach((tr) => {
        tr.addEventListener("click", async () => {
          const det = await api(`/api/executors/${tr.dataset.execId}`);
          const e = det.executor;
          const canAddExp = state.user.role === "sys_admin" || (state.user.role === "org_admin" && state.user.executor_id === e.id);
          openModal(
            `Исполнитель: ${e.name}`,
            `
            <div class="form-stack">
              <div class="small"><strong>БИН:</strong> <span class="mono">${esc(e.bin)}</span> · <strong>Аккредитация:</strong> ${esc(e.accreditation_no)} (до ${esc(e.accreditation_valid_until)})</div>
              <div class="small"><strong>Руководитель:</strong> ${esc(e.director_name)} · <strong>Контакты:</strong> ${esc(e.phone)} · ${esc(e.email)}</div>
              <div class="small"><strong>Реквизиты:</strong> ${esc(e.bank_name)}, ИИК <span class="mono">${esc(e.iban)}</span>, БИК ${esc(e.bik)}</div>
              <hr style="border:none;border-top:1px solid var(--border);" />
              <div style="display:flex;justify-content:space-between;align-items:center;">
                <strong>Сотрудники и аттестованные эксперты (${det.experts.length})</strong>
                ${canAddExp ? `<button class="btn btn-primary btn-sm" id="btn-add-exp-inline">+ Добавить эксперта</button>` : ""}
              </div>
              ${det.experts.map((u) => `
                <div style="padding:8px;border:1px solid var(--border);border-radius:8px;font-size:0.84rem;">
                  <strong>${esc(u.full_name)}</strong> <span class="badge badge-neutral">${esc(u.position)}</span>
                  <div class="muted small">ИИН: ${esc(u.iin)} · Аттестат: ${esc(u.attestation_no || "-")} (до ${esc(u.attestation_valid_until || "-")})</div>
                  ${u.expert_sections ? `<div class="small">Разделы: ${esc(u.expert_sections)}</div>` : ""}
                </div>
              `).join("")}
            </div>
            `
          );
          const addExpBtn = document.getElementById("btn-add-exp-inline");
          if (addExpBtn) {
            addExpBtn.addEventListener("click", () => openAddExpertModal(e.id, e.name));
          }
        });
      });
    }

    function openAddExpertModal(execId, execName) {
      openModal(
        `Новый эксперт в ${execName}`,
        `
        <form id="add-exp-form" class="form-stack">
          <div class="form-row-2">
            <label class="field"><span>ФИО эксперта *</span><input id="ex-name" required /></label>
            <label class="field"><span>ИИН (12 цифр) *</span><input id="ex-iin" maxlength="12" pattern="\\d{12}" required /></label>
          </div>
          <div class="form-row-2">
            <label class="field"><span>Роль</span>
              <select id="ex-role"><option value="expert">Эксперт по разделу</option><option value="group_lead">Руководитель группы</option><option value="signer">Подписант</option></select>
            </label>
            <label class="field"><span>Номер аттестата</span><input id="ex-att" placeholder="АЭ-00950" /></label>
          </div>
          <div class="form-row-2">
            <label class="field"><span>Аттестат действителен до</span><input type="date" id="ex-att-date" value="2029-12-31" /></label>
            <label class="field"><span>Разделы экспертизы</span><input id="ex-sec" placeholder="АР, КР, ОВ, ВК" /></label>
          </div>
          <label class="field"><span>Ограничения конфликта интересов (БИНы через запятую)</span><input id="ex-conf" placeholder="Необязательно" /></label>
          <button type="submit" class="btn btn-primary">Добавить эксперта и выпустить ЭЦП</button>
        </form>
      `
      );
      document.getElementById("add-exp-form").addEventListener("submit", async (e) => {
        e.preventDefault();
        try {
          await api(`/api/executors/${execId}/experts`, {
            method: "POST",
            body: JSON.stringify({
              full_name: document.getElementById("ex-name").value.trim(),
              iin: document.getElementById("ex-iin").value.trim(),
              role: document.getElementById("ex-role").value,
              attestation_no: document.getElementById("ex-att").value.trim(),
              attestation_valid_until: document.getElementById("ex-att-date").value,
              expert_sections: document.getElementById("ex-sec").value.trim(),
              conflict_orgs: document.getElementById("ex-conf").value.trim(),
            }),
          });
          closeModal();
          toast("Эксперт добавлен и получил тестовую ЭЦП (.p12)", "success");
          loadExecutors();
        } catch (err) {
          toast(err.message, "error");
        }
      });
    }

    document.getElementById("exec-filter-btn").addEventListener("click", loadExecutors);
    const addBtn = document.getElementById("btn-add-exec");
    if (addBtn) {
      addBtn.addEventListener("click", () => {
        openModal(
          "Добавить исполнителя (экспертную организацию)",
          `
          <form id="add-exec-form" class="form-stack">
            <label class="field"><span>Наименование организации *</span><input id="ae-org-name" required placeholder="ТОО «КазЭкспертЦентр»" /></label>
            <div class="form-row-2">
              <label class="field"><span>БИН (12 цифр) *</span><input id="ae-bin" maxlength="12" pattern="\\d{12}" required /></label>
              <label class="field"><span>№ Свидетельства об аккредитации *</span><input id="ae-acc" required placeholder="АКК-РК-00410" /></label>
            </div>
            <div class="form-row-2">
              <label class="field"><span>ФИО руководителя *</span><input id="ae-dir" required /></label>
              <label class="field"><span>ИИН руководителя (12 цифр) *</span><input id="ae-dir-iin" maxlength="12" pattern="\\d{12}" required /></label>
            </div>
            <label class="field"><span>Специализации</span><input id="ae-specs" placeholder="Гражданское строительство, Пром. объекты, Сметы" /></label>
            <div class="form-row-2">
              <label class="field"><span>Регион</span><input id="ae-reg" value="г. Астана" /></label>
              <label class="field"><span>ИИК (IBAN)</span><input id="ae-iban" placeholder="KZ..." /></label>
            </div>
            <button type="submit" class="btn btn-primary">Сохранить в базу исполнителей</button>
          </form>
        `
        );
        document.getElementById("add-exec-form").addEventListener("submit", async (e) => {
          e.preventDefault();
          try {
            await api("/api/executors", {
              method: "POST",
              body: JSON.stringify({
                name: document.getElementById("ae-org-name").value.trim(),
                bin: document.getElementById("ae-bin").value.trim(),
                accreditation_no: document.getElementById("ae-acc").value.trim(),
                director_name: document.getElementById("ae-dir").value.trim(),
                director_iin: document.getElementById("ae-dir-iin").value.trim(),
                specializations: document.getElementById("ae-specs").value.trim(),
                region: document.getElementById("ae-reg").value.trim(),
                iban: document.getElementById("ae-iban").value.trim(),
              }),
            });
            closeModal();
            toast("Экспертная организация добавлена в базу исполнителей", "success");
            loadExecutors();
          } catch (err) {
            toast(err.message, "error");
          }
        });
      });
    }
    loadExecutors();
  }

  // ==================== VIEW 7: CONFIGURABLE DOCS & AUTOMATION TEMPLATES ====================
  async function renderAutomationPage() {
    const container = document.getElementById("view-container");
    const canEdit = ["sys_admin", "org_admin", "group_lead", "signer"].includes(state.user.role);
    container.innerHTML = `
      <div class="page-header">
        <div>
          <h2>${t("nav_automation")}</h2>
          <p>Настраиваемый перечень определённых документов и шаблоны автоматической генерации Договоров, АВР и Заключений (.docx)</p>
        </div>
      </div>

      <div class="tab-pills">
        <button class="tab-pill ${state.automationTab === "doc_types" ? "active" : ""}" data-atab="doc_types">${window.icon("clipboard-list", 15)} Определённые документы (Чек-лист)</button>
        <button class="tab-pill ${state.automationTab === "templates" ? "active" : ""}" data-atab="templates">${window.icon("file-text", 15)} Шаблоны автоматизации документов</button>
      </div>
      <div id="auto-tab-box"></div>
    `;

    container.querySelectorAll("[data-atab]").forEach((btn) => {
      btn.addEventListener("click", () => {
        state.automationTab = btn.dataset.atab;
        renderAutomationPage();
      });
    });

    const box = document.getElementById("auto-tab-box");
    if (state.automationTab === "doc_types") {
      const data = await api("/api/document-types");
      box.innerHTML = `
        <div class="action-banner">
          <div>
            <strong>Гибкий справочник определённых документов</strong>
            <div class="small muted">Когда поступит финальный список требуемых документов от заказчика, любой новый документ можно добавить прямо здесь за 10 секунд - он сразу появится в чек-листе всех заявок.</div>
          </div>
          ${canEdit ? `<button class="btn btn-primary" id="btn-add-dt">+ Добавить тип документа</button>` : ""}
        </div>
        <div class="card">
          <div class="table-wrap">
            <table class="data-table">
              <thead>
                <tr><th>Код</th><th>Название (RU / ҚАЗ)</th><th>Обязательность</th><th>Форматы и лимит</th><th>Действия</th></tr>
              </thead>
              <tbody>
                ${data.items.map((dt) => `
                  <tr>
                    <td class="mono small">${esc(dt.code)}</td>
                    <td>
                      <strong>${esc(dt.name_ru)}</strong>
                      <div class="muted small">${esc(dt.name_kz)}</div>
                      <div class="muted small">${esc(dt.description || "")}</div>
                    </td>
                    <td>${dt.is_required ? `<span class="badge badge-rev">Обязательный</span>` : `<span class="badge badge-neutral">Опциональный</span>`}</td>
                    <td class="small">${esc(dt.allowed_formats)} (до ${dt.max_size_mb} МБ)</td>
                    <td>
                      ${canEdit ? `
                        <button class="btn btn-outline btn-sm" data-toggle-req="${dt.id}" data-cur="${dt.is_required}">${dt.is_required ? "Сделать опц." : "Сделать обяз."}</button>
                        <button class="btn btn-outline btn-sm" data-arch-dt="${dt.id}">Убрать</button>
                      ` : `<span class="muted small">Только просмотр</span>`}
                    </td>
                  </tr>
                `).join("")}
              </tbody>
            </table>
          </div>
        </div>
      `;

      const addDtBtn = document.getElementById("btn-add-dt");
      if (addDtBtn) {
        addDtBtn.addEventListener("click", () => {
          openModal(
            "Добавить определённый документ в чек-лист",
            `
            <form id="add-dt-form" class="form-stack">
              <div class="form-row-2">
                <label class="field"><span>Код документа *</span><input id="dt-code" placeholder="ECO_ заключ -> ECO_PART" required /></label>
                <label class="field"><span>Обязательность</span>
                  <select id="dt-req"><option value="1">Обязательный</option><option value="0">Дополнительный</option></select>
                </label>
              </div>
              <label class="field"><span>Наименование (RU) *</span><input id="dt-ru" placeholder="Раздел «Охрана окружающей среды» (ООС)" required /></label>
              <label class="field"><span>Наименование (ҚАЗ)</span><input id="dt-kz" placeholder="Қоршаған ортаны қорғау бөлімі" /></label>
              <div class="form-row-2">
                <label class="field"><span>Разрешённые форматы</span><input id="dt-fmt" value="pdf,docx,xlsx,dwg,zip" /></label>
                <label class="field"><span>Макс. размер (МБ)</span><input type="number" id="dt-mb" value="50" min="1" /></label>
              </div>
              <label class="field"><span>Описание / подсказка</span><input id="dt-desc" placeholder="Требования к оформлению документа..." /></label>
              <button type="submit" class="btn btn-primary">Добавить в справочник</button>
            </form>
          `
          );
          document.getElementById("add-dt-form").addEventListener("submit", async (e) => {
            e.preventDefault();
            try {
              await api("/api/document-types", {
                method: "POST",
                body: JSON.stringify({
                  code: document.getElementById("dt-code").value.trim(),
                  name_ru: document.getElementById("dt-ru").value.trim(),
                  name_kz: document.getElementById("dt-kz").value.trim(),
                  is_required: document.getElementById("dt-req").value === "1",
                  allowed_formats: document.getElementById("dt-fmt").value.trim(),
                  max_size_mb: Number(document.getElementById("dt-mb").value || 50),
                  description: document.getElementById("dt-desc").value.trim(),
                }),
              });
              closeModal();
              toast("Новый документ добавлен в обязательный перечень!", "success");
              renderAutomationPage();
            } catch (err) {
              toast(err.message, "error");
            }
          });
        });
      }

      box.querySelectorAll("[data-toggle-req]").forEach((btn) => {
        btn.addEventListener("click", async () => {
          const cur = Number(btn.dataset.cur) === 1;
          await api(`/api/document-types/${btn.dataset.toggleReq}`, {
            method: "PUT",
            body: JSON.stringify({ is_required: !cur }),
          });
          toast("Настройка обязательности обновлена", "success");
          renderAutomationPage();
        });
      });
      box.querySelectorAll("[data-arch-dt]").forEach((btn) => {
        btn.addEventListener("click", async () => {
          await api(`/api/document-types/${btn.dataset.archDt}`, { method: "DELETE" });
          toast("Документ архивирован", "info");
          renderAutomationPage();
        });
      });
    } else {
      const data = await api("/api/document-templates");
      box.innerHTML = `
        <div class="card">
          <div class="card-title"><span>Доступные переменные автоподстановки</span></div>
          <div>${data.placeholders.map((p) => `<span class="chip" data-copy="${esc(p)}">${esc(p)}</span>`).join("")}</div>
        </div>
        ${data.items.map((tpl) => `
          <div class="card">
            <div class="card-title">
              <span>${esc(tpl.name_ru)} <span class="badge badge-neutral mono">${esc(tpl.code)}</span></span>
              ${canEdit ? `<button class="btn btn-primary btn-sm" data-save-tpl="${esc(tpl.code)}">Сохранить шаблон</button>` : ""}
            </div>
            <textarea id="tpl-body-${esc(tpl.code)}" rows="10" style="width:100%;font-family:Consolas,monospace;font-size:0.84rem;padding:10px;border:1px solid #cbd5e1;border-radius:8px;" ${canEdit ? "" : "disabled"}>${esc(tpl.body_template)}</textarea>
          </div>
        `).join("")}
      `;
      box.querySelectorAll("[data-copy]").forEach((chip) => {
        chip.addEventListener("click", () => {
          navigator.clipboard && navigator.clipboard.writeText(chip.dataset.copy);
          toast(`Скопировано: ${chip.dataset.copy}`, "info");
        });
      });
      box.querySelectorAll("[data-save-tpl]").forEach((btn) => {
        btn.addEventListener("click", async () => {
          const code = btn.dataset.saveTpl;
          const body_template = document.getElementById(`tpl-body-${code}`).value;
          try {
            await api(`/api/document-templates/${code}`, {
              method: "PUT",
              body: JSON.stringify({ body_template }),
            });
            toast(`Шаблон «${code}» сохранён! Новые .docx документы будут использовать его.`, "success");
          } catch (err) {
            toast(err.message, "error");
          }
        });
      });
    }
  }

  // ==================== VIEW 8: PORTAL OUTBOX & AUDIT LOGS ====================
  async function renderAuditPage() {
    const container = document.getElementById("view-container");
    const canDispatch = ["sys_admin", "org_admin", "group_lead", "signer", "tech_support"].includes(state.user.role);
    container.innerHTML = `
      <div class="page-header">
        <div>
          <h2>${t("nav_audit")}</h2>
          <p>Контролируемый обмен с государственным Порталом (ТЗ п. 5.5) и защищённый журнал аудита действий (ТЗ п. 8)</p>
        </div>
        <a class="btn btn-outline" href="/api/audit-logs/export?token=${encodeURIComponent(state.token)}">${window.icon("download", 15)} Выгрузить журнал (CSV)</a>
      </div>
      <div class="tab-pills">
        <button class="tab-pill ${state.auditTab === "portal" ? "active" : ""}" data-autab="portal">${window.icon("landmark", 15)} Очередь гос. Портала</button>
        <button class="tab-pill ${state.auditTab === "logs" ? "active" : ""}" data-autab="logs">${window.icon("scroll-text", 15)} Журнал аудита ИБ</button>
      </div>
      <div id="audit-tab-box"></div>
    `;

    container.querySelectorAll("[data-autab]").forEach((btn) => {
      btn.addEventListener("click", () => {
        state.auditTab = btn.dataset.autab;
        renderAuditPage();
      });
    });

    const box = document.getElementById("audit-tab-box");
    if (state.auditTab === "portal") {
      const data = await api("/api/portal-outbox");
      box.innerHTML = `
        <div class="card">
          <div class="table-wrap">
            <table class="data-table">
              <thead>
                <tr><th>Корреляционный ID</th><th>Заявка</th><th>Событие</th><th>Статус</th><th>Квитанция Портала</th><th></th></tr>
              </thead>
              <tbody>
                ${data.items.map((p) => `
                  <tr>
                    <td class="mono small">${esc(p.correlation_id)}</td>
                    <td><span class="app-num-pill">${esc(p.application_number)}</span><div class="muted small">${esc(p.application_title)}</div></td>
                    <td><strong>${esc(p.event_type)}</strong></td>
                    <td><span class="badge ${p.status === "delivered" ? "badge-done" : "badge-contract"}">${esc(p.status)}</span></td>
                    <td class="mono small">${esc(p.receipt_number || "Ожидает отправки")}</td>
                    <td>${p.status !== "delivered" && canDispatch ? `<button class="btn btn-primary btn-sm" data-disp="${p.id}">Отправить в API</button>` : ""}</td>
                  </tr>
                `).join("") || `<tr><td colspan="6" class="muted">Очередь пуста</td></tr>`}
              </tbody>
            </table>
          </div>
        </div>
      `;
      box.querySelectorAll("[data-disp]").forEach((btn) => {
        btn.addEventListener("click", async () => {
          try {
            const res = await api(`/api/portal-outbox/${btn.dataset.disp}/dispatch`, { method: "POST" });
            toast(`Передано в гос. Портал! Квитанция: ${res.item.receipt_number}`, "success");
            renderAuditPage();
          } catch (err) {
            toast(err.message, "error");
          }
        });
      });
    } else {
      const data = await api("/api/audit-logs?limit=150");
      box.innerHTML = `
        <div class="card">
          <div class="table-wrap">
            <table class="data-table">
              <thead>
                <tr><th>Время</th><th>Пользователь и роль</th><th>Действие</th><th>Сущность</th><th>Подробности</th></tr>
              </thead>
              <tbody>
                ${data.items.map((l) => `
                  <tr>
                    <td class="small mono">${formatDate(l.created_at)}</td>
                    <td class="small"><strong>${esc(l.actor_name)}</strong><div class="muted">${esc(l.actor_role)} ${l.actor_iin ? `· ИИН ${esc(l.actor_iin)}` : ""}</div></td>
                    <td><span class="badge badge-neutral mono">${esc(l.action)}</span></td>
                    <td class="small mono">${esc(l.entity_type)} #${esc(l.entity_id)}</td>
                    <td class="small">${esc(l.details)}</td>
                  </tr>
                `).join("")}
              </tbody>
            </table>
          </div>
        </div>
      `;
    }
  }

  // ==================== RICH CHAT MEDIA HELPERS (PHOTO, VIDEO, GIF, FILE) ====================
  function detectClientMediaKind(fileOrName) {
    const name = typeof fileOrName === "string" ? fileOrName : (fileOrName && fileOrName.name) || "";
    const type = typeof fileOrName === "object" && fileOrName ? (fileOrName.type || "").toLowerCase() : "";
    const ext = name.includes(".") ? name.split(".").pop().toLowerCase() : "";
    if (ext === "gif" || type === "image/gif") return "gif";
    if (["jpg", "jpeg", "png", "webp", "bmp", "avif"].includes(ext) || type.startsWith("image/")) return "image";
    if (["mp4", "m4v", "webm", "mov", "ogv", "ogg", "avi", "mkv"].includes(ext) || type.startsWith("video/")) return "video";
    return "file";
  }

  function mediaPreviewLabel(filename) {
    if (!filename) return "";
    const k = detectClientMediaKind(filename);
    if (k === "gif") return `GIF: ${filename}`;
    if (k === "image") return `Фото: ${filename}`;
    if (k === "video") return `Видео: ${filename}`;
    return `Файл: ${filename}`;
  }

  function buildMediaAttachmentHtml(m, baseUrl) {
    if (!m.attachment_name) return "";
    const kind = m.attachment_kind || detectClientMediaKind(m.attachment_name);
    const inlineUrl = `${baseUrl}?inline=1&token=${encodeURIComponent(state.token)}`;
    const downloadUrl = `${baseUrl}?token=${encodeURIComponent(state.token)}`;
    const noTextCls = !m.body ? " no-text" : "";

    if (kind === "image" || kind === "gif") {
      return `
        <div class="chat-media-wrap${noTextCls}">
          ${kind === "gif" ? `<span class="chat-gif-badge">GIF</span>` : ""}
          <img class="chat-media-img" src="${inlineUrl}" alt="${esc(m.attachment_name)}" loading="lazy"
               data-lightbox-src="${inlineUrl}" data-lightbox-dl="${downloadUrl}" data-lightbox-name="${esc(m.attachment_name)}" />
          <div class="chat-media-footer">
            <span style="overflow:hidden;text-overflow:ellipsis;white-space:nowrap;">${esc(m.attachment_name)} (${formatSize(m.attachment_size)})</span>
            <a href="${downloadUrl}">Скачать</a>
          </div>
        </div>
      `;
    }
    if (kind === "video") {
      return `
        <div class="chat-media-wrap${noTextCls}">
          <video class="chat-media-video" controls preload="metadata" playsinline src="${inlineUrl}"></video>
          <div class="chat-media-footer">
            <span style="overflow:hidden;text-overflow:ellipsis;white-space:nowrap;">${esc(m.attachment_name)} (${formatSize(m.attachment_size)})</span>
            <a href="${downloadUrl}">Скачать</a>
          </div>
        </div>
      `;
    }
    return `
      <a class="chat-attachment" href="${downloadUrl}">
        ${window.icon("paperclip", 14)} ${esc(m.attachment_name)} (${formatSize(m.attachment_size)})
      </a>
    `;
  }

  function bindMediaLightbox(containerEl) {
    if (!containerEl) return;
    containerEl.querySelectorAll("[data-lightbox-src]").forEach((img) => {
      if (img.dataset.lbBound) return;
      img.dataset.lbBound = "1";
      img.addEventListener("click", () => {
        const src = img.dataset.lightboxSrc;
        const dl = img.dataset.lightboxDl;
        const name = img.dataset.lightboxName || "Изображение";
        openModal(
          name,
          `
          <img class="lightbox-img" src="${src}" alt="${esc(name)}" />
          <div style="margin-top:12px;display:flex;justify-content:flex-end;gap:8px;">
            <a class="btn btn-primary btn-sm" href="${dl}">${window.icon("download", 14)} Скачать оригинал</a>
          </div>
          `
        );
      });
    });
  }

  function buildMediaPickerHtml(prefix) {
    return `
      <div id="${prefix}-pending-bar" class="pending-media-bar hidden"></div>
      <input type="file" id="${prefix}-pick-photo" accept="image/jpeg,image/png,image/webp,image/bmp,image/avif,image/*" class="hidden" />
      <input type="file" id="${prefix}-pick-video" accept="video/mp4,video/webm,video/quicktime,video/ogg,video/x-msvideo,video/x-matroska,video/*" class="hidden" />
      <input type="file" id="${prefix}-pick-gif" accept="image/gif,.gif" class="hidden" />
      <input type="file" id="${prefix}-pick-file" class="hidden" />
    `;
  }

  function buildMediaButtonsHtml(prefix) {
    return `
      <div class="media-btn-group">
        <button type="button" class="media-pick-btn" data-media-trigger="${prefix}-pick-photo" title="Прикрепить фото (JPG, PNG, WEBP)">${window.icon("image", 15)} Фото</button>
        <button type="button" class="media-pick-btn" data-media-trigger="${prefix}-pick-video" title="Прикрепить видео (MP4, WebM, MOV до 150 МБ)">${window.icon("video", 15)} Видео</button>
        <button type="button" class="media-pick-btn" data-media-trigger="${prefix}-pick-gif" title="Прикрепить GIF-анимацию">${window.icon("film", 15)} GIF</button>
        <button type="button" class="media-pick-btn" data-media-trigger="${prefix}-pick-file" title="Прикрепить любой документ или архив">${window.icon("paperclip", 15)} Файл</button>
      </div>
    `;
  }

  function initMediaPicker(rootEl, prefix, opts = {}) {
    const { dropTarget = null, pasteTarget = null } = opts;
    const pendingBar = rootEl.querySelector(`#${prefix}-pending-bar`);
    const inputs = [
      rootEl.querySelector(`#${prefix}-pick-photo`),
      rootEl.querySelector(`#${prefix}-pick-video`),
      rootEl.querySelector(`#${prefix}-pick-gif`),
      rootEl.querySelector(`#${prefix}-pick-file`),
    ].filter(Boolean);

    let selectedFile = null;
    let previewObjectUrl = null;

    function revokePreview() {
      if (previewObjectUrl) {
        URL.revokeObjectURL(previewObjectUrl);
        previewObjectUrl = null;
      }
    }

    function setFile(file) {
      revokePreview();
      if (!file) {
        selectedFile = null;
        inputs.forEach((inp) => (inp.value = ""));
        if (pendingBar) {
          pendingBar.innerHTML = "";
          pendingBar.classList.add("hidden");
        }
        return;
      }
      if (file.size > 150 * 1024 * 1024) {
        toast("Файл слишком большой (максимум 150 МБ)", "error");
        return;
      }
      selectedFile = file;
      if (!pendingBar) return;

      const kind = detectClientMediaKind(file);
      let thumbHtml = `<div class="pending-media-icon">${window.icon("paperclip", 18)}</div>`;
      let kindBadge = `<span class="badge badge-neutral">Файл</span>`;
      if (kind === "image" || kind === "gif") {
        previewObjectUrl = URL.createObjectURL(file);
        thumbHtml = `<img class="pending-media-thumb" src="${previewObjectUrl}" alt="" />`;
        kindBadge = kind === "gif" ? `<span class="badge badge-support">GIF</span>` : `<span class="badge badge-app">Фото</span>`;
      } else if (kind === "video") {
        previewObjectUrl = URL.createObjectURL(file);
        thumbHtml = `<video class="pending-media-thumb" src="${previewObjectUrl}" muted playsinline></video>`;
        kindBadge = `<span class="badge badge-progress">Видео</span>`;
      }

      pendingBar.innerHTML = `
        ${thumbHtml}
        <div class="pending-media-info">
          <div class="pending-media-name">${esc(file.name)}</div>
          <div class="small muted" style="display:flex;align-items:center;gap:6px;margin-top:2px;">
            ${kindBadge}
            <span>${formatSize(file.size)}</span>
          </div>
        </div>
        <button type="button" class="file-clear" id="${prefix}-pending-clear" title="Убрать вложение">&times;</button>
      `;
      pendingBar.classList.remove("hidden");
      const clearBtn = pendingBar.querySelector(`#${prefix}-pending-clear`);
      if (clearBtn) clearBtn.addEventListener("click", () => setFile(null));
    }

    rootEl.querySelectorAll(`[data-media-trigger^="${prefix}-"]`).forEach((btn) => {
      btn.addEventListener("click", () => {
        const target = rootEl.querySelector(`#${btn.dataset.mediaTrigger}`);
        if (target) target.click();
      });
    });

    inputs.forEach((inp) => {
      inp.addEventListener("change", () => {
        if (inp.files && inp.files[0]) {
          setFile(inp.files[0]);
        }
      });
    });

    if (pasteTarget) {
      pasteTarget.addEventListener("paste", (e) => {
        const items = e.clipboardData && e.clipboardData.items;
        if (!items) return;
        for (const item of items) {
          if (item.kind === "file") {
            const f = item.getAsFile();
            if (f) {
              setFile(f);
              break;
            }
          }
        }
      });
    }

    if (dropTarget) {
      dropTarget.addEventListener("dragover", (e) => {
        e.preventDefault();
        dropTarget.classList.add("drag-over");
      });
      dropTarget.addEventListener("dragleave", () => {
        dropTarget.classList.remove("drag-over");
      });
      dropTarget.addEventListener("drop", (e) => {
        e.preventDefault();
        dropTarget.classList.remove("drag-over");
        if (e.dataTransfer && e.dataTransfer.files && e.dataTransfer.files[0]) {
          setFile(e.dataTransfer.files[0]);
        }
      });
    }

    return {
      getFile: () => selectedFile,
      clear: () => setFile(null),
    };
  }

  // ==================== APPLICATION CHAT (CUSTOMER <-> EXECUTOR) ====================
  function buildAppChatBubblesHtml(messages, appId) {
    if (!messages || !messages.length) {
      return `<div class="muted small" style="text-align:center;margin:auto;padding:30px 10px;">
        Сообщений пока нет. Напишите сообщение или отправьте фото, видео, GIF или файл.
      </div>`;
    }
    let lastDay = "";
    return messages
      .map((m) => {
        const day = dateDayKey(m.created_at);
        let dividerHtml = "";
        if (day && day !== lastDay) {
          lastDay = day;
          dividerHtml = `<div class="chat-date-divider">${esc(formatDateSeparator(m.created_at))}</div>`;
        }
        const isMine = Number(m.sender_id) === Number(state.user.id);
        const roleLabel = state.lang === "kz" ? (m.sender_role_label_kz || m.sender_role) : (m.sender_role_label_ru || m.sender_role);
        const sideLabel = m.sender_side === "customer" ? "Заказчик" : m.sender_side === "operator" ? "Оператор" : "Исполнитель";
        const attachHtml = buildMediaAttachmentHtml(m, `/api/applications/${appId}/chat/${m.id}/attachment`);
        return `
          ${dividerHtml}
          <div class="chat-row ${isMine ? "mine" : "theirs"}">
            <div class="chat-meta">
              <span class="chat-meta-sender">${esc(m.sender_name)}</span>
              <span class="chat-meta-role">${esc(sideLabel)} · ${esc(roleLabel)}</span>
              <span>${formatTimeOnly(m.created_at)}</span>
            </div>
            <div class="chat-bubble">${m.body ? `<div>${esc(m.body)}</div>` : ""}${attachHtml}</div>
          </div>
        `;
      })
      .join("");
  }

  async function mountAppChatWidget(targetEl, appId, opts = {}) {
    clearPollTimer();
    const { embedded = false, onMessageSent = null } = opts;
    targetEl.innerHTML = `<div class="skel-block"><i class="skel w60"></i><i class="skel w90"></i><i class="skel w75"></i><i class="skel w40"></i></div>`;

    let lastMsgCount = -1;
    let lastMsgId = -1;

    async function loadMessages(scrollIfChanged = true) {
      const chatData = await api(`/api/applications/${appId}/chat`);
      const msgs = chatData.messages || [];
      const newestId = msgs.length ? msgs[msgs.length - 1].id : 0;
      const changed = msgs.length !== lastMsgCount || newestId !== lastMsgId;

      const listEl = targetEl.querySelector("#app-chat-messages");
      if (!listEl) {
        const a = chatData.application;
        targetEl.innerHTML = `
          <div class="${embedded ? "chat-embedded" : ""}" style="${embedded ? "" : "display:flex;flex-direction:column;height:100%;min-height:0;"}">
            <div class="chat-header">
              <div style="min-width:0;">
                <div style="display:flex;align-items:center;gap:8px;flex-wrap:wrap;">
                  <span class="chat-header-title">${esc(a.title)}</span>
                  <span class="app-num-pill">${esc(a.application_number)}</span>
                  ${stageDotLabel(a.status)}
                </div>
                <div class="muted small" style="margin-top:2px;">
                  ${esc(a.customer_name)} · ${esc(a.executor_name)}
                </div>
              </div>
              ${!embedded ? `<button class="btn btn-outline btn-sm" id="chat-open-app-btn">Открыть заявку ${window.icon("external-link", 13)}</button>` : ""}
            </div>
            <div id="app-chat-messages" class="chat-messages">
              ${buildAppChatBubblesHtml(msgs, appId)}
            </div>
            ${chatData.can_send ? `
              <form id="app-chat-form" class="chat-composer">
                ${buildMediaPickerHtml("appchat")}
                <div class="chat-composer-row">
                  <textarea id="app-chat-input" rows="2" placeholder="Напишите сообщение или перетащите фото, видео, GIF или файл..."></textarea>
                  <button type="submit" class="btn btn-primary" id="app-chat-send-btn">${window.icon("send", 14)} Отправить</button>
                </div>
                <div class="chat-composer-tools">
                  ${buildMediaButtonsHtml("appchat")}
                  <span class="muted small">Enter - отправить · до 150 МБ</span>
                </div>
              </form>
            ` : `
              <div class="chat-composer muted small">Режим только просмотра для вашей роли.</div>
            `}
          </div>
        `;

        const openAppBtn = targetEl.querySelector("#chat-open-app-btn");
        if (openAppBtn) {
          openAppBtn.addEventListener("click", () => navigate("app_detail", { appId, appTab: "chat" }));
        }

        const form = targetEl.querySelector("#app-chat-form");
        const input = targetEl.querySelector("#app-chat-input");
        const sendBtn = targetEl.querySelector("#app-chat-send-btn");
        if (form && input) {
          const mediaPicker = initMediaPicker(form, "appchat", { dropTarget: form, pasteTarget: input });
          input.addEventListener("keydown", (e) => {
            if (e.key === "Enter" && !e.shiftKey) {
              e.preventDefault();
              form.requestSubmit();
            }
          });
          form.addEventListener("submit", async (e) => {
            e.preventDefault();
            const text = input.value.trim();
            const file = mediaPicker.getFile();
            if (!text && !file) return;
            if (sendBtn) {
              sendBtn.disabled = true;
              sendBtn.textContent = file ? "Загрузка..." : "Отправка...";
            }
            try {
              if (file) {
                const fd = new FormData();
                fd.append("body", text);
                fd.append("file", file);
                await api(`/api/applications/${appId}/chat`, { method: "POST", body: fd });
              } else {
                await api(`/api/applications/${appId}/chat`, {
                  method: "POST",
                  body: JSON.stringify({ body: text }),
                });
              }
              input.value = "";
              mediaPicker.clear();
              await loadMessages(true);
              refreshUnreadBadges();
              if (onMessageSent) onMessageSent();
            } catch (err) {
              toast(err.message, "error");
            } finally {
              if (sendBtn) {
                sendBtn.disabled = false;
                sendBtn.textContent = "Отправить";
              }
            }
          });
        }
        const msgBox = targetEl.querySelector("#app-chat-messages");
        if (msgBox) {
          bindMediaLightbox(msgBox);
          msgBox.scrollTop = msgBox.scrollHeight;
        }
      } else if (changed) {
        const nearBottom = listEl.scrollHeight - listEl.scrollTop - listEl.clientHeight < 120;
        listEl.innerHTML = buildAppChatBubblesHtml(msgs, appId);
        bindMediaLightbox(listEl);
        if (scrollIfChanged || nearBottom) {
          listEl.scrollTop = listEl.scrollHeight;
        }
      }
      lastMsgCount = msgs.length;
      lastMsgId = newestId;
    }

    try {
      await loadMessages(true);
      refreshUnreadBadges();
      state.pollTimer = setInterval(() => {
        loadMessages(false).catch(() => {});
      }, 4000);
    } catch (err) {
      targetEl.innerHTML = `<div class="card">Ошибка загрузки чата: ${esc(err.message)}</div>`;
    }
  }

  function renderAppChatTab(tabBox, data) {
    mountAppChatWidget(tabBox, data.application.id, { embedded: true });
  }

  // ==================== VIEW 9: CHAT HUB (CUSTOMER <-> EXECUTOR MESSENGER) ====================
  async function renderChatHubPage() {
    const container = document.getElementById("view-container");
    container.innerHTML = `
      <div class="page-header" style="margin-bottom:12px;">
        <div>
          <h2>Чат по заявкам</h2>
          <p>Переписка и обмен файлами между заказчиком и исполнителем</p>
        </div>
      </div>
      <div class="messenger-layout">
        <div class="messenger-sidebar">
          <div class="messenger-sidebar-head">
            <input type="text" id="chat-thread-search" value="${esc(state.chatSearch)}" placeholder="Поиск по № заявки, объекту, организации..." style="width:100%;padding:7px 10px;border:1px solid var(--border);border-radius:var(--radius-sm);font-size:13px;background:#fff;" />
          </div>
          <div id="chat-threads-list" class="messenger-list">
            <div class="skel-block"><i class="skel w60"></i><i class="skel w90"></i><i class="skel w75"></i><i class="skel w40"></i></div>
          </div>
        </div>
        <div id="chat-hub-main" class="messenger-main">
          <div class="muted" style="margin:auto;padding:24px;">Выберите заявку слева, чтобы открыть переписку</div>
        </div>
      </div>
    `;

    async function loadThreads(autoOpenFirst = false) {
      const qs = state.chatSearch ? `?q=${encodeURIComponent(state.chatSearch)}` : "";
      const data = await api(`/api/chat/threads${qs}`);
      const threads = data.threads || [];
      const listEl = document.getElementById("chat-threads-list");
      if (!listEl) return;

      if (!threads.length) {
        listEl.innerHTML = `<div class="muted small" style="padding:16px">Доступных заявок для переписки не найдено.</div>`;
        return;
      }

      if (autoOpenFirst && (!state.selectedChatAppId || !threads.some((x) => Number(x.application_id) === Number(state.selectedChatAppId)))) {
        state.selectedChatAppId = threads[0].application_id;
      }

      listEl.innerHTML = threads
        .map((th) => {
          const active = Number(th.application_id) === Number(state.selectedChatAppId);
          const previewText = th.last_message_body || mediaPreviewLabel(th.last_message_attachment);
          const preview = previewText
            ? `${esc(th.last_message_sender)}: ${esc(previewText)}`
            : "Сообщений пока нет";
          return `
            <div class="thread-item ${active ? "active" : ""}" data-chat-app="${th.application_id}">
              <div class="thread-item-top">
                <span class="thread-num">${esc(th.application_number)}</span>
                <div style="display:flex;align-items:center;gap:6px;">
                  ${th.unread_count > 0 ? `<span class="unread-pill">${th.unread_count}</span>` : ""}
                  <span class="thread-time">${th.last_message_at ? formatShortTimeOrDate(th.last_message_at) : ""}</span>
                </div>
              </div>
              <div class="thread-item-title">${esc(th.title)}</div>
              <div class="thread-item-orgs">${esc(th.customer_name)} · ${esc(th.executor_name)}</div>
              <div class="thread-item-foot">
                <div class="thread-item-preview" style="flex:1;min-width:0;">${preview}</div>
                ${stageDotLabel(th.status)}
              </div>
            </div>
          `;
        })
        .join("");

      listEl.querySelectorAll("[data-chat-app]").forEach((el) => {
        el.addEventListener("click", () => {
          state.selectedChatAppId = Number(el.dataset.chatApp);
          loadThreads(false);
          openActiveThread();
        });
      });
    }

    function openActiveThread() {
      const mainEl = document.getElementById("chat-hub-main");
      if (!mainEl || !state.selectedChatAppId) return;
      mountAppChatWidget(mainEl, state.selectedChatAppId, {
        embedded: false,
        onMessageSent: () => loadThreads(false),
      });
    }

    const searchInput = document.getElementById("chat-thread-search");
    let searchDebounce = null;
    searchInput.addEventListener("input", () => {
      state.chatSearch = searchInput.value.trim();
      clearTimeout(searchDebounce);
      searchDebounce = setTimeout(() => loadThreads(false), 250);
    });

    try {
      await loadThreads(true);
      if (state.selectedChatAppId) {
        openActiveThread();
      }
    } catch (err) {
      container.innerHTML = `<div class="card">Ошибка загрузки чатов: ${esc(err.message)}</div>`;
    }
  }

  // ==================== VIEW 10: TECH SUPPORT & DEDICATED SUPPORT CONSOLE ====================
  async function renderSupportPage() {
    const container = document.getElementById("view-container");
    const isAgent = isSupportAgentRole(state.user.role);
    const isDiag = isAgent && state.supportTab === "diagnostics";
    setFixedViewport(!isDiag);

    container.innerHTML = `
      <div class="support-top-bar">
        <div class="support-top-left">
          <h2>${isAgent ? "Техническая поддержка" : "Техническая поддержка"}</h2>
          ${
            isAgent
              ? `
            <div class="support-seg-tabs">
              <button class="support-seg-btn ${state.supportTab === "tickets" ? "active" : ""}" data-suptab="tickets">${window.icon("ticket", 14)} Обращения</button>
              <button class="support-seg-btn ${state.supportTab === "diagnostics" ? "active" : ""}" data-suptab="diagnostics">${window.icon("activity", 14)} Диагностика</button>
            </div>
          `
              : `<span class="muted small">support@ncis-kve.kz · +7 (7172) 55-00-99</span>`
          }
        </div>
        <div style="display:flex;gap:8px;align-items:center;">
          <button class="btn btn-primary btn-sm" id="btn-new-support-ticket">${window.icon("plus", 14)} Новое обращение</button>
        </div>
      </div>

      <div id="support-main-content" style="${!isDiag ? "flex:1;min-height:0;display:flex;flex-direction:column;overflow:hidden;" : ""}"></div>
    `;

    document.getElementById("btn-new-support-ticket").addEventListener("click", openCreateSupportTicketModal);
    container.querySelectorAll("[data-suptab]").forEach((btn) => {
      btn.addEventListener("click", () => {
        state.supportTab = btn.dataset.suptab;
        clearPollTimer();
        renderSupportPage();
      });
    });

    const mainBox = document.getElementById("support-main-content");
    if (isAgent && state.supportTab === "diagnostics") {
      renderSupportDiagnosticsTab(mainBox);
    } else {
      renderSupportTicketsWorkspace(mainBox, isAgent);
    }
  }

  async function openCreateSupportTicketModal() {
    let apps = [];
    try {
      const aData = await api("/api/applications");
      apps = aData.items || [];
    } catch {}

    openModal(
      "Новое обращение в техническую поддержку",
      `
      <form id="create-ticket-form" class="form-stack">
        <label class="field">
          <span>Тема проблемы *</span>
          <input type="text" id="st-subject" required placeholder="Например: Не удаётся подписать договор файлом .p12" />
        </label>
        <div class="form-row-2">
          <label class="field">
            <span>Категория проблемы</span>
            <select id="st-category">
              <option value="ecp">ЭЦП и сертификаты (.p12 / .pfx)</option>
              <option value="documents">Загрузка и генерация документов</option>
              <option value="workflow">Работа с заявкой / процессом</option>
              <option value="access">Доступ и учётная запись</option>
              <option value="bug">Ошибка в системе / баг</option>
              <option value="other">Другой технический вопрос</option>
            </select>
          </label>
          <label class="field">
            <span>Приоритет</span>
            <select id="st-priority">
              <option value="low">Низкий</option>
              <option value="normal" selected>Обычный</option>
              <option value="high">Высокий</option>
              <option value="critical">Критический (блокирует работу)</option>
            </select>
          </label>
        </div>
        <label class="field">
          <span>Связанная заявка (необязательно)</span>
          <select id="st-app">
            <option value="">- Не привязано к конкретной заявке -</option>
            ${apps.map((a) => `<option value="${a.id}">${esc(a.application_number)} - ${esc(a.title)}</option>`).join("")}
          </select>
        </label>
        <label class="field">
          <span>Подробное описание проблемы *</span>
          <textarea id="st-desc" rows="4" required placeholder="Опишите, что произошло, какой текст ошибки появился и на каком шаге..."></textarea>
        </label>
        <div class="field">
          <span>Вложение: фото, видео, GIF или файл (необязательно, до 150 МБ)</span>
          ${buildMediaPickerHtml("newticket")}
          ${buildMediaButtonsHtml("newticket")}
        </div>
        <div style="display:flex;justify-content:flex-end;gap:8px;margin-top:6px;">
          <button type="button" class="btn btn-outline" id="st-cancel">Отмена</button>
          <button type="submit" class="btn btn-primary" id="st-submit-btn">Отправить в техподдержку</button>
        </div>
      </form>
      `
    );

    const ticketForm = document.getElementById("create-ticket-form");
    const ticketDesc = document.getElementById("st-desc");
    const ticketMedia = initMediaPicker(ticketForm, "newticket", { dropTarget: ticketForm, pasteTarget: ticketDesc });

    document.getElementById("st-cancel").addEventListener("click", closeModal);
    ticketForm.addEventListener("submit", async (e) => {
      e.preventDefault();
      const techCtx = `Browser: ${navigator.userAgent.slice(0, 120)} | Lang: ${state.lang} | View: ${state.currentView}`;
      const file = ticketMedia.getFile();
      const appVal = document.getElementById("st-app").value;
      const subBtn = document.getElementById("st-submit-btn");
      if (subBtn) {
        subBtn.disabled = true;
        subBtn.textContent = file ? "Загрузка..." : "Отправка...";
      }

      try {
        let res;
        if (file) {
          const fd = new FormData();
          fd.append("subject", document.getElementById("st-subject").value.trim());
          fd.append("category", document.getElementById("st-category").value);
          fd.append("priority", document.getElementById("st-priority").value);
          if (appVal) fd.append("application_id", appVal);
          fd.append("description", document.getElementById("st-desc").value.trim());
          fd.append("tech_context", techCtx);
          fd.append("file", file);
          res = await api("/api/support/tickets", { method: "POST", body: fd });
        } else {
          res = await api("/api/support/tickets", {
            method: "POST",
            body: JSON.stringify({
              subject: document.getElementById("st-subject").value.trim(),
              category: document.getElementById("st-category").value,
              priority: document.getElementById("st-priority").value,
              application_id: appVal ? Number(appVal) : null,
              description: document.getElementById("st-desc").value.trim(),
              tech_context: techCtx,
            }),
          });
        }
        ticketMedia.clear();
        closeModal();
        toast(`Создано обращение ${res.ticket.ticket_number}! Специалист техподдержки ответит в ближайшее время.`, "success");
        state.supportTab = "tickets";
        state.selectedTicketId = res.ticket.id;
        renderSupportPage();
      } catch (err) {
        toast(err.message, "error");
        if (subBtn) {
          subBtn.disabled = false;
          subBtn.textContent = "Отправить в техподдержку";
        }
      }
    });
  }

  function buildSupportMessagesHtml(messages, ticketId) {
    if (!messages || !messages.length) {
      return `<div class="muted small" style="text-align:center;margin:auto;padding:24px;">Сообщений пока нет</div>`;
    }
    let lastDay = "";
    return messages
      .map((m) => {
        const day = dateDayKey(m.created_at);
        let dividerHtml = "";
        if (day && day !== lastDay) {
          lastDay = day;
          dividerHtml = `<div class="chat-date-divider">${esc(formatDateSeparator(m.created_at))}</div>`;
        }
        const isMine = Number(m.sender_id) === Number(state.user.id);
        const isInternal = Number(m.is_internal) === 1;
        const isFromAgent = isSupportAgentRole(m.sender_role);
        const roleLabel = state.lang === "kz" ? (m.sender_role_label_kz || m.sender_role) : (m.sender_role_label_ru || m.sender_role);
        const attachHtml = buildMediaAttachmentHtml(m, `/api/support/tickets/${ticketId}/messages/${m.id}/attachment`);
        const rowClass = isInternal
          ? "chat-row internal"
          : `chat-row ${isMine ? "mine" : "theirs"} ${isFromAgent ? "support-agent" : ""}`;
        return `
          ${dividerHtml}
          <div class="${rowClass}">
            <div class="chat-meta">
              <span class="chat-meta-sender">${esc(m.sender_name)}</span>
              ${isInternal ? `<span class="badge badge-contract">${window.icon("lock", 11)} Внутренняя заметка</span>` : isFromAgent ? `<span class="chat-meta-role">Техподдержка</span>` : `<span class="chat-meta-role">${esc(roleLabel)}</span>`}
              <span>${formatTimeOnly(m.created_at)}</span>
            </div>
            <div class="chat-bubble">${m.body ? `<div>${esc(m.body)}</div>` : ""}${attachHtml}</div>
          </div>
        `;
      })
      .join("");
  }

  async function renderSupportTicketsWorkspace(box, isAgent) {
    box.innerHTML = `<div class="skel-block"><i class="skel w60"></i><i class="skel w90"></i><i class="skel w75"></i><i class="skel w40"></i></div>`;
    try {
      const qs = new URLSearchParams();
      if (state.supportFilterStatus !== "all") qs.set("status", state.supportFilterStatus);
      if (state.supportFilterPriority !== "all") qs.set("priority", state.supportFilterPriority);
      if (isAgent && state.supportFilterAssigned !== "all") qs.set("assigned", state.supportFilterAssigned);
      if (state.supportSearch) qs.set("q", state.supportSearch);

      const data = await api(`/api/support/tickets?${qs.toString()}`);
      const c = data.counts || {};
      const items = data.items || [];

      if (items.length && (!state.selectedTicketId || !items.some((x) => Number(x.id) === Number(state.selectedTicketId)))) {
        state.selectedTicketId = items[0].id;
      }

      const statuses = [
        ["all", `Все (${c.total || 0})`],
        ["open", `Открытые (${c.open || 0})`],
        ["in_progress", `В работе (${c.in_progress || 0})`],
        ["waiting_user", `Ждут ответа (${c.waiting_user || 0})`],
        ["resolved", `Решённые (${c.resolved || 0})`],
        ["closed", `Закрытые (${c.closed || 0})`],
      ];

      box.innerHTML = `
        <div class="messenger-layout">
          <div class="messenger-sidebar">
            <div class="messenger-sidebar-head" style="display:flex;flex-direction:column;gap:6px;">
              <input type="text" id="sup-q" value="${esc(state.supportSearch)}" placeholder="Поиск по № SUP-, теме, ФИО, ИИН..." style="width:100%;padding:6px 9px;border:1px solid var(--border);border-radius:var(--radius-sm);font-size:13px;background:#fff;" />
              <div style="display:flex;gap:6px;">
                <select id="sup-st-filter" style="flex:1;padding:5px 7px;border:1px solid var(--border);border-radius:var(--radius-sm);font-size:12px;background:#fff;">
                  ${statuses.map(([st, lbl]) => `<option value="${st}" ${state.supportFilterStatus === st ? "selected" : ""}>${esc(lbl)}</option>`).join("")}
                </select>
                <select id="sup-prio-filter" style="flex:1;padding:5px 7px;border:1px solid var(--border);border-radius:var(--radius-sm);font-size:12px;background:#fff;">
                  <option value="all">Приоритет: все</option>
                  <option value="critical" ${state.supportFilterPriority === "critical" ? "selected" : ""}>Критический</option>
                  <option value="high" ${state.supportFilterPriority === "high" ? "selected" : ""}>Высокий</option>
                  <option value="normal" ${state.supportFilterPriority === "normal" ? "selected" : ""}>Обычный</option>
                  <option value="low" ${state.supportFilterPriority === "low" ? "selected" : ""}>Низкий</option>
                </select>
                ${
                  isAgent
                    ? `
                  <select id="sup-assign-filter" style="flex:1;padding:5px 7px;border:1px solid var(--border);border-radius:var(--radius-sm);font-size:12px;background:#fff;">
                    <option value="all" ${state.supportFilterAssigned === "all" ? "selected" : ""}>Все</option>
                    <option value="unassigned" ${state.supportFilterAssigned === "unassigned" ? "selected" : ""}>Без исп. (${c.unassigned || 0})</option>
                    <option value="mine" ${state.supportFilterAssigned === "mine" ? "selected" : ""}>Мои</option>
                  </select>
                `
                    : ""
                }
              </div>
            </div>
            <div id="support-tickets-list" class="messenger-list">
              ${
                items
                  .map((tk) => {
                    const active = Number(tk.id) === Number(state.selectedTicketId);
                    return `
                      <div class="thread-item ${active ? "active" : ""}" data-ticket-id="${tk.id}">
                        <div class="thread-item-top">
                          <span class="thread-num">${esc(tk.ticket_number)}</span>
                          <div style="display:flex;gap:5px;align-items:center;">
                            ${tk.unread_count > 0 ? `<span class="unread-pill">${tk.unread_count}</span>` : ""}
                            <span class="thread-time">${formatShortTimeOrDate(tk.last_message_at || tk.updated_at)}</span>
                          </div>
                        </div>
                        <div class="thread-item-title">${esc(tk.subject)}</div>
                        ${isAgent ? `<div class="thread-item-orgs">${esc(tk.requester_name)} · ${esc(categoryLabel(tk.category))}</div>` : `<div class="thread-item-orgs">${esc(categoryLabel(tk.category))}${tk.application_number ? ` · ${esc(tk.application_number)}` : ""}</div>`}
                        <div class="thread-item-foot">
                          <div class="thread-item-preview" style="flex:1;min-width:0;">${esc(tk.last_message_preview || mediaPreviewLabel(tk.last_message_attachment) || tk.description)}</div>
                          ${supportStatusBadge(tk.status)}
                        </div>
                      </div>
                    `;
                  })
                  .join("") || `<div class="muted small" style="padding:18px;">Обращений не найдено. Нажмите «Новое обращение», если вам нужна техническая помощь.</div>`
              }
            </div>
          </div>
          <div id="support-ticket-detail" class="messenger-main">
            <div class="muted" style="margin:auto;padding:24px;">Выберите обращение из списка слева</div>
          </div>
        </div>
      `;

      document.getElementById("sup-st-filter").addEventListener("change", (e) => {
        state.supportFilterStatus = e.target.value;
        clearPollTimer();
        renderSupportTicketsWorkspace(box, isAgent);
      });

      const qInput = document.getElementById("sup-q");
      let qDeb = null;
      qInput.addEventListener("input", () => {
        state.supportSearch = qInput.value.trim();
        clearTimeout(qDeb);
        qDeb = setTimeout(() => {
          clearPollTimer();
          renderSupportTicketsWorkspace(box, isAgent);
        }, 300);
      });

      document.getElementById("sup-prio-filter").addEventListener("change", (e) => {
        state.supportFilterPriority = e.target.value;
        clearPollTimer();
        renderSupportTicketsWorkspace(box, isAgent);
      });

      const assignSel = document.getElementById("sup-assign-filter");
      if (assignSel) {
        assignSel.addEventListener("change", (e) => {
          state.supportFilterAssigned = e.target.value;
          clearPollTimer();
          renderSupportTicketsWorkspace(box, isAgent);
        });
      }

      box.querySelectorAll("[data-ticket-id]").forEach((el) => {
        el.addEventListener("click", () => {
          state.selectedTicketId = Number(el.dataset.ticketId);
          box.querySelectorAll("[data-ticket-id]").forEach((x) => x.classList.toggle("active", Number(x.dataset.ticketId) === state.selectedTicketId));
          mountSupportTicketDetail(document.getElementById("support-ticket-detail"), state.selectedTicketId, isAgent, () =>
            renderSupportTicketsWorkspace(box, isAgent)
          );
        });
      });

      if (state.selectedTicketId && items.some((x) => Number(x.id) === Number(state.selectedTicketId))) {
        mountSupportTicketDetail(document.getElementById("support-ticket-detail"), state.selectedTicketId, isAgent, () =>
          renderSupportTicketsWorkspace(box, isAgent)
        );
      }
    } catch (err) {
      box.innerHTML = `<div class="card">Ошибка загрузки обращений: ${esc(err.message)}</div>`;
    }
  }

  async function mountSupportTicketDetail(detailEl, ticketId, isAgent, onTicketUpdated) {
    clearPollTimer();
    detailEl.innerHTML = `<div class="skel-block"><i class="skel w60"></i><i class="skel w90"></i><i class="skel w75"></i><i class="skel w40"></i></div>`;

    let lastMsgCount = -1;
    let lastMsgId = -1;

    async function loadDetail(fullRender = false) {
      const det = await api(`/api/support/tickets/${ticketId}`);
      const tk = det.ticket;
      const msgs = det.messages || [];
      const newestId = msgs.length ? msgs[msgs.length - 1].id : 0;
      const changed = msgs.length !== lastMsgCount || newestId !== lastMsgId;

      const msgBoxExisting = detailEl.querySelector("#support-messages-list");
      if (!msgBoxExisting || fullRender) {
        const agents = det.support_agents || [];
        const isClosed = tk.status === "closed";

        detailEl.innerHTML = `
          <div class="chat-header" style="padding:10px 16px;">
            <div style="min-width:0;">
              <div style="display:flex;align-items:center;gap:7px;flex-wrap:wrap;">
                <span class="chat-header-title">${esc(tk.subject)}</span>
                <span class="app-num-pill">${esc(tk.ticket_number)}</span>
                ${supportStatusBadge(tk.status)}
                ${priorityBadge(tk.priority)}
              </div>
              <div class="small muted" style="margin-top:2px;display:flex;flex-wrap:wrap;gap:4px 12px;">
                <span><strong>${esc(tk.requester_name)}</strong> (${esc(tk.requester_role_label_ru || tk.requester_role)})</span>
                <span class="mono">ИИН ${esc(tk.requester_iin || "-")}</span>
                ${tk.requester_cert_serial ? `<span class="mono">ЭЦП ${esc(tk.requester_cert_serial.slice(0, 8))} до ${esc(tk.requester_cert_valid_to || "-")}</span>` : ""}
                ${isAgent ? `<span>Сессий: ${tk.requester_active_sessions || 0}</span>` : ""}
                ${tk.application_id ? `<button class="btn btn-outline btn-sm" id="sup-open-linked-app" style="padding:1px 7px;font-size:11.5px;">${esc(tk.application_number)}</button>` : ""}
              </div>
              ${tk.resolution_summary ? `<div class="small" style="color:var(--success);margin-top:3px;"><strong>Итог решения:</strong> ${esc(tk.resolution_summary)}</div>` : ""}
            </div>
            <div style="display:flex;gap:6px;flex-wrap:wrap;">
              ${
                !isAgent && !isClosed
                  ? `<button class="btn btn-success btn-sm" id="sup-user-close">${window.icon("check", 13)} Проблема решена</button>`
                  : !isAgent && isClosed
                  ? `<button class="btn btn-outline btn-sm" id="sup-user-reopen">Переоткрыть</button>`
                  : ""
              }
            </div>
          </div>

          ${
            isAgent
              ? `
            <div class="support-controls-bar">
              ${!tk.assigned_to ? `<button class="btn btn-teal btn-sm" id="sup-take-btn">${window.icon("wrench", 13)} В работу</button>` : ""}
              <select id="sup-ctrl-status" title="Статус обращения">
                <option value="open" ${tk.status === "open" ? "selected" : ""}>Открыто</option>
                <option value="in_progress" ${tk.status === "in_progress" ? "selected" : ""}>В работе</option>
                <option value="waiting_user" ${tk.status === "waiting_user" ? "selected" : ""}>Ожидает ответа</option>
                <option value="resolved" ${tk.status === "resolved" ? "selected" : ""}>Решено</option>
                <option value="closed" ${tk.status === "closed" ? "selected" : ""}>Закрыто</option>
              </select>
              <select id="sup-ctrl-prio" title="Приоритет">
                <option value="low" ${tk.priority === "low" ? "selected" : ""}>Низкий</option>
                <option value="normal" ${tk.priority === "normal" ? "selected" : ""}>Обычный</option>
                <option value="high" ${tk.priority === "high" ? "selected" : ""}>Высокий</option>
                <option value="critical" ${tk.priority === "critical" ? "selected" : ""}>Критический</option>
              </select>
              <select id="sup-ctrl-agent" title="Ответственный специалист">
                <option value="">Не назначен</option>
                ${agents.map((ag) => `<option value="${ag.id}" ${Number(tk.assigned_to) === Number(ag.id) ? "selected" : ""}>${esc(ag.full_name)}</option>`).join("")}
              </select>
              <button class="btn btn-success btn-sm" id="sup-resolve-btn">${window.icon("check", 13)} Решить</button>
              <button class="btn btn-outline btn-sm" id="sup-reset-user-sess" title="Сбросить активные сессии заявителя">${window.icon("refresh-cw", 13)} Сессии</button>
              <button class="btn btn-outline btn-sm" id="sup-reissue-user-p12" title="Перевыпустить тестовый .p12 заявителя">${window.icon("key-round", 13)} .p12</button>
            </div>
          `
              : ""
          }

          <div id="support-messages-list" class="chat-messages">
            ${buildSupportMessagesHtml(msgs, ticketId)}
          </div>

          <form id="sup-msg-form" class="chat-composer">
            ${buildMediaPickerHtml("supchat")}
            <div class="chat-composer-row">
              <textarea id="sup-msg-input" rows="1" placeholder="${
                isAgent
                  ? "Напишите ответ пользователю или прикрепите фото / видео / GIF / файл..."
                  : "Опишите детали или перетащите фото / видео / GIF / файл..."
              }"></textarea>
              <button type="submit" class="btn ${isAgent ? "btn-teal" : "btn-primary"}" id="sup-msg-send-btn">${window.icon("send", 14)} Отправить</button>
            </div>
            <div class="chat-composer-tools">
              <div style="display:flex;gap:8px;align-items:center;flex-wrap:wrap;">
                ${buildMediaButtonsHtml("supchat")}
                ${
                  isAgent
                    ? `
                  <label class="small" style="display:inline-flex;align-items:center;gap:4px;cursor:pointer;">
                    <input type="checkbox" id="sup-msg-internal" />
                    <span>Внутренняя заметка</span>
                  </label>
                  <label class="small" style="display:inline-flex;align-items:center;gap:4px;cursor:pointer;">
                    <input type="checkbox" id="sup-msg-wait-user" />
                    <span>Ожидает ответа</span>
                  </label>
                `
                    : ""
                }
              </div>
              <span class="muted small">Enter - отправить</span>
            </div>
          </form>
        `;

        const linkedAppBtn = detailEl.querySelector("#sup-open-linked-app");
        if (linkedAppBtn) {
          linkedAppBtn.addEventListener("click", () => navigate("app_detail", { appId: Number(tk.application_id) }));
        }

        const userCloseBtn = detailEl.querySelector("#sup-user-close");
        if (userCloseBtn) {
          userCloseBtn.addEventListener("click", async () => {
            await api(`/api/support/tickets/${ticketId}/update`, { method: "POST", body: JSON.stringify({ status: "closed" }) });
            toast("Обращение закрыто", "success");
            onTicketUpdated();
          });
        }
        const userReopenBtn = detailEl.querySelector("#sup-user-reopen");
        if (userReopenBtn) {
          userReopenBtn.addEventListener("click", async () => {
            await api(`/api/support/tickets/${ticketId}/update`, { method: "POST", body: JSON.stringify({ status: "open" }) });
            toast("Обращение переоткрыто", "info");
            onTicketUpdated();
          });
        }

        if (isAgent) {
          const takeBtn = detailEl.querySelector("#sup-take-btn");
          if (takeBtn) {
            takeBtn.addEventListener("click", async () => {
              await api(`/api/support/tickets/${ticketId}/update`, { method: "POST", body: JSON.stringify({ take: true }) });
              toast("Обращение принято в работу", "success");
              onTicketUpdated();
            });
          }
          detailEl.querySelector("#sup-ctrl-status").addEventListener("change", async (e) => {
            await api(`/api/support/tickets/${ticketId}/update`, { method: "POST", body: JSON.stringify({ status: e.target.value }) });
            toast("Статус обращения обновлён", "success");
            onTicketUpdated();
          });
          detailEl.querySelector("#sup-ctrl-prio").addEventListener("change", async (e) => {
            await api(`/api/support/tickets/${ticketId}/update`, { method: "POST", body: JSON.stringify({ priority: e.target.value }) });
            toast("Приоритет обновлён", "success");
            onTicketUpdated();
          });
          detailEl.querySelector("#sup-ctrl-agent").addEventListener("change", async (e) => {
            const val = e.target.value ? Number(e.target.value) : null;
            await api(`/api/support/tickets/${ticketId}/update`, { method: "POST", body: JSON.stringify({ assigned_to: val }) });
            toast("Ответственный специалист обновлён", "success");
            onTicketUpdated();
          });
          detailEl.querySelector("#sup-resolve-btn").addEventListener("click", () => {
            openModal(
              `Завершение решения по ${tk.ticket_number}`,
              `
              <form id="sup-res-form" class="form-stack">
                <label class="field">
                  <span>Описание выполненного технического решения *</span>
                  <textarea id="sup-res-text" rows="3" required placeholder="Например: Сброшены зависшие сессии и перевыпущен тестовый сертификат .p12...">${esc(tk.resolution_summary || "")}</textarea>
                </label>
                <div style="display:flex;justify-content:flex-end;gap:8px;">
                  <button type="button" class="btn btn-outline" id="sup-res-cancel">Отмена</button>
                  <button type="submit" class="btn btn-success">Отметить как «Решено»</button>
                </div>
              </form>
              `
            );
            document.getElementById("sup-res-cancel").addEventListener("click", closeModal);
            document.getElementById("sup-res-form").addEventListener("submit", async (ev) => {
              ev.preventDefault();
              try {
                await api(`/api/support/tickets/${ticketId}/update`, {
                  method: "POST",
                  body: JSON.stringify({
                    status: "resolved",
                    resolution_summary: document.getElementById("sup-res-text").value.trim(),
                  }),
                });
                closeModal();
                toast(`Обращение ${tk.ticket_number} отмечено как решённое`, "success");
                onTicketUpdated();
              } catch (err) {
                toast(err.message, "error");
              }
            });
          });

          detailEl.querySelector("#sup-reset-user-sess").addEventListener("click", async () => {
            try {
              const r = await api(`/api/support/diagnostics/users/${tk.requester_id}/reset-sessions`, { method: "POST" });
              toast(`Сброшено активных сессий заявителя: ${r.removed_sessions}`, "success");
              loadDetail(true);
            } catch (err) {
              toast(err.message, "error");
            }
          });

          detailEl.querySelector("#sup-reissue-user-p12").addEventListener("click", async () => {
            try {
              const r = await api(`/api/support/diagnostics/users/${tk.requester_id}/reissue-p12`, { method: "POST" });
              toast(`Ключ ЭЦП (.p12) перевыпущен! Новый серт. № ${r.certificate_serial}`, "success");
              loadDetail(true);
            } catch (err) {
              toast(err.message, "error");
            }
          });
        }

        const msgForm = detailEl.querySelector("#sup-msg-form");
        const msgInput = detailEl.querySelector("#sup-msg-input");
        const msgSendBtn = detailEl.querySelector("#sup-msg-send-btn");
        const supMediaPicker = initMediaPicker(msgForm, "supchat", { dropTarget: msgForm, pasteTarget: msgInput });
        msgInput.addEventListener("keydown", (e) => {
          if (e.key === "Enter" && !e.shiftKey) {
            e.preventDefault();
            msgForm.requestSubmit();
          }
        });
        msgForm.addEventListener("submit", async (e) => {
          e.preventDefault();
          const body = msgInput.value.trim();
          const file = supMediaPicker.getFile();
          if (!body && !file) return;
          const isInternalEl = detailEl.querySelector("#sup-msg-internal");
          const waitUserEl = detailEl.querySelector("#sup-msg-wait-user");
          const isInternal = Boolean(isInternalEl && isInternalEl.checked);
          const setStatus = waitUserEl && waitUserEl.checked && !isInternal ? "waiting_user" : "";

          if (msgSendBtn) {
            msgSendBtn.disabled = true;
            msgSendBtn.textContent = file ? "Загрузка..." : "Отправка...";
          }
          try {
            if (file) {
              const fd = new FormData();
              fd.append("body", body);
              fd.append("is_internal", isInternal ? "true" : "false");
              if (setStatus) fd.append("set_status", setStatus);
              fd.append("file", file);
              await api(`/api/support/tickets/${ticketId}/messages`, { method: "POST", body: fd });
            } else {
              await api(`/api/support/tickets/${ticketId}/messages`, {
                method: "POST",
                body: JSON.stringify({ body, is_internal: isInternal, set_status: setStatus }),
              });
            }
            msgInput.value = "";
            supMediaPicker.clear();
            if (isInternalEl) isInternalEl.checked = false;
            if (waitUserEl) waitUserEl.checked = false;
            await loadDetail(true);
            refreshUnreadBadges();
          } catch (err) {
            toast(err.message, "error");
          } finally {
            if (msgSendBtn) {
              msgSendBtn.disabled = false;
              msgSendBtn.textContent = "Отправить";
            }
          }
        });

        const msgBox = detailEl.querySelector("#support-messages-list");
        if (msgBox) {
          bindMediaLightbox(msgBox);
          msgBox.scrollTop = msgBox.scrollHeight;
        }
      } else if (changed) {
        const nearBottom = msgBoxExisting.scrollHeight - msgBoxExisting.scrollTop - msgBoxExisting.clientHeight < 120;
        msgBoxExisting.innerHTML = buildSupportMessagesHtml(msgs, ticketId);
        bindMediaLightbox(msgBoxExisting);
        if (nearBottom) msgBoxExisting.scrollTop = msgBoxExisting.scrollHeight;
      }

      lastMsgCount = msgs.length;
      lastMsgId = newestId;
    }

    try {
      await loadDetail(true);
      refreshUnreadBadges();
      state.pollTimer = setInterval(() => {
        loadDetail(false).catch(() => {});
      }, 4000);
    } catch (err) {
      detailEl.innerHTML = `<div class="card">Ошибка загрузки обращения: ${esc(err.message)}</div>`;
    }
  }

  async function renderSupportDiagnosticsTab(box) {
    box.innerHTML = `<div class="muted">Выполняется диагностика системы...</div>`;
    try {
      const data = await api("/api/support/diagnostics");
      const h = data.health;
      box.innerHTML = `
        <div class="kpi-grid">
          <div class="kpi-card">
            <div class="kpi-label">Хранилище и SQLite БД</div>
            <div class="kpi-value" style="font-size:1.3rem;color:${h.storage_ok ? "var(--success)" : "var(--danger)"}">${h.storage_ok ? "Исправно" : "Ошибка"}</div>
            <div class="kpi-sub">БД: ${formatSize(h.db_size_bytes)} · Java ${esc(h.java_version)}</div>
          </div>
          <div class="kpi-card">
            <div class="kpi-label">Файлы в хранилище</div>
            <div class="kpi-value">${h.uploads_count + h.generated_count}</div>
            <div class="kpi-sub">Загружено: ${h.uploads_count} · DOCX: ${h.generated_count} · Ключей: ${h.keys_count}</div>
          </div>
          <div class="kpi-card">
            <div class="kpi-label">Пользователи и сессии</div>
            <div class="kpi-value">${h.active_sessions}</div>
            <div class="kpi-sub">Активных сессий · Пользователей: ${h.total_users} (откл.: ${h.inactive_users})</div>
          </div>
          <div class="kpi-card">
            <div class="kpi-label">Очередь гос. Портала</div>
            <div class="kpi-value">${h.portal_queued + h.portal_failed}</div>
            <div class="kpi-sub">В очереди: ${h.portal_queued} · Ошибок: ${h.portal_failed} · Доставлено: ${h.portal_delivered}</div>
          </div>
        </div>

        <div class="card">
          <div class="card-title">
            <span>Диагностика учётных записей, ЭЦП и сессий (${data.users.length})</span>
            <button class="btn btn-outline btn-sm" id="diag-refresh-btn">${window.icon("refresh-cw", 14)} Обновить</button>
          </div>
          <div class="table-wrap">
            <table class="data-table">
              <thead>
                <tr><th>Пользователь</th><th>Роль</th><th>Сертификат ЭЦП</th><th>Сессии</th><th>Статус</th><th>Технические действия</th></tr>
              </thead>
              <tbody>
                ${data.users
                  .map(
                    (u) => `
                  <tr>
                    <td>
                      <strong>${esc(u.full_name)}</strong>
                      <div class="muted small mono">ИИН ${esc(u.iin)}${u.org_bin ? ` · БИН ${esc(u.org_bin)}` : ""}</div>
                      ${u.org_name ? `<div class="muted small">${esc(u.org_name)}</div>` : ""}
                    </td>
                    <td class="small">${esc(u.role_label_ru || u.role)}</td>
                    <td class="small">
                      <div class="mono">${esc((u.certificate_serial || "-").slice(0, 12))}</div>
                      <div class="muted">до ${esc(u.certificate_valid_to || "-")} · ${u.has_p12 ? ".p12 есть" : "⚠️ нет .p12"}</div>
                    </td>
                    <td><strong>${u.active_sessions || 0}</strong></td>
                    <td>${u.is_active ? `<span class="badge badge-done">Активен</span>` : `<span class="badge badge-rev">Отключён</span>`}</td>
                    <td>
                      <div style="display:flex;gap:5px;flex-wrap:wrap;">
                        <button class="btn btn-outline btn-sm" data-diag-reset="${u.id}">Сброс сессий</button>
                        <button class="btn btn-outline btn-sm" data-diag-reissue="${u.id}">Перевыпуск .p12</button>
                        ${Number(u.id) !== Number(state.user.id) && u.role !== "sys_admin" ? `<button class="btn btn-outline btn-sm" data-diag-toggle="${u.id}">${u.is_active ? "Отключить" : "Активировать"}</button>` : ""}
                      </div>
                    </td>
                  </tr>
                `
                  )
                  .join("")}
              </tbody>
            </table>
          </div>
        </div>

        <div class="card">
          <div class="card-title"><span>Недоставленные сообщения гос. Портала (${data.portal_pending.length})</span></div>
          <div class="table-wrap">
            <table class="data-table">
              <thead>
                <tr><th>ID корреляции</th><th>Заявка</th><th>Событие</th><th>Статус / Попытки</th><th>Действие</th></tr>
              </thead>
              <tbody>
                ${
                  data.portal_pending
                    .map(
                      (p) => `
                  <tr>
                    <td class="mono small">${esc(p.correlation_id)}</td>
                    <td><span class="app-num-pill">${esc(p.application_number)}</span> <span class="small">${esc(p.application_title)}</span></td>
                    <td><strong>${esc(p.event_type)}</strong></td>
                    <td><span class="badge badge-contract">${esc(p.status)}</span> <span class="muted small">(${p.attempts || 0})</span></td>
                    <td><button class="btn btn-primary btn-sm" data-diag-dispatch="${p.id}">Повторить отправку</button></td>
                  </tr>
                `
                    )
                    .join("") || `<tr><td colspan="5" class="muted">Все события Портала доставлены без ошибок </td></tr>`
                }
              </tbody>
            </table>
          </div>
        </div>
      `;

      document.getElementById("diag-refresh-btn").addEventListener("click", () => renderSupportDiagnosticsTab(box));
      box.querySelectorAll("[data-diag-reset]").forEach((btn) => {
        btn.addEventListener("click", async () => {
          try {
            const r = await api(`/api/support/diagnostics/users/${btn.dataset.diagReset}/reset-sessions`, { method: "POST" });
            toast(`Сессии сброшены (удалено: ${r.removed_sessions})`, "success");
            renderSupportDiagnosticsTab(box);
          } catch (err) {
            toast(err.message, "error");
          }
        });
      });
      box.querySelectorAll("[data-diag-reissue]").forEach((btn) => {
        btn.addEventListener("click", async () => {
          try {
            const r = await api(`/api/support/diagnostics/users/${btn.dataset.diagReissue}/reissue-p12`, { method: "POST" });
            toast(`Новый тестовый ключ .p12 выпущен (серт. ${r.certificate_serial}, пароль 123456)`, "success");
            renderSupportDiagnosticsTab(box);
          } catch (err) {
            toast(err.message, "error");
          }
        });
      });
      box.querySelectorAll("[data-diag-toggle]").forEach((btn) => {
        btn.addEventListener("click", async () => {
          try {
            const r = await api(`/api/support/diagnostics/users/${btn.dataset.diagToggle}/toggle-active`, { method: "POST" });
            toast(r.is_active ? "Учётная запись активирована" : "Учётная запись отключена", "info");
            renderSupportDiagnosticsTab(box);
          } catch (err) {
            toast(err.message, "error");
          }
        });
      });
      box.querySelectorAll("[data-diag-dispatch]").forEach((btn) => {
        btn.addEventListener("click", async () => {
          try {
            const r = await api(`/api/portal-outbox/${btn.dataset.diagDispatch}/dispatch`, { method: "POST" });
            toast(`Отправлено в Портал! Квитанция: ${r.item.receipt_number}`, "success");
            renderSupportDiagnosticsTab(box);
          } catch (err) {
            toast(err.message, "error");
          }
        });
      });
    } catch (err) {
      box.innerHTML = `<div class="card">Ошибка диагностики: ${esc(err.message)}</div>`;
    }
  }

  // ==================== BOOTSTRAP ====================
  async function init() {
    applyStaticIcons();
    applyStaticI18n();
    setupAuthEvents();

    document.querySelectorAll(".lang-btn").forEach((btn) => {
      btn.addEventListener("click", () => {
        state.lang = btn.dataset.lang;
        localStorage.setItem("ncis_lang", state.lang);
        applyStaticI18n();
        if (state.user) {
          renderUserHeader();
          navigate(state.currentView);
        } else {
          loadDemoKeys();
        }
      });
    });

    document.querySelectorAll(".nav-item").forEach((btn) => {
      btn.addEventListener("click", () => navigate(btn.dataset.view));
    });

    document.getElementById("modal-close").addEventListener("click", closeModal);
    document.getElementById("modal-backdrop").addEventListener("click", (e) => {
      if (e.target.id === "modal-backdrop") closeModal();
    });

    document.getElementById("topbar-new-app-btn").addEventListener("click", openCreateApplicationModal);
    const topSupportBtn = document.getElementById("topbar-support-btn");
    if (topSupportBtn) {
      topSupportBtn.addEventListener("click", () => navigate("support"));
    }

    function triggerTopSearch() {
      const q = document.getElementById("global-search-input").value.trim();
      navigate("search", { searchQuery: q });
    }
    document.getElementById("global-search-btn").addEventListener("click", triggerTopSearch);
    document.getElementById("global-search-input").addEventListener("keydown", (e) => {
      if (e.key === "Enter") triggerTopSearch();
    });

    document.getElementById("btn-switch-user").addEventListener("click", () => {
      clearPollTimer();
      document.getElementById("app-shell").classList.add("hidden");
      document.getElementById("auth-screen").classList.remove("hidden");
      loadDemoKeys();
    });

    document.getElementById("btn-logout").addEventListener("click", async () => {
      try {
        await api("/api/auth/logout", { method: "POST" });
      } catch {}
      clearSession();
    });

    if (state.token) {
      try {
        const res = await api("/api/auth/me");
        setSession(state.token, res.user);
        return;
      } catch {
        clearSession();
        return;
      }
    }
    loadDemoKeys();
  }

  document.addEventListener("DOMContentLoaded", init);
})();
