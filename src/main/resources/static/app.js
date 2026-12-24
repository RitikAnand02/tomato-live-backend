(() => {
  const POLL_MS = 1500;
  const state = {
    live: true,
    pollTimer: null,
    tickTimer: null,
    orderFilter: "all",
    sideTab: "offers",
    status: null,
    riders: [],
    orders: [],
    offers: [],
    fetchedAtMs: 0,
    prevOrderMap: null,
    prevOfferMap: null,
    logs: [],
  };

  const $ = (id) => document.getElementById(id);

  function esc(val) {
    return String(val ?? "")
      .replace(/&/g, "&amp;")
      .replace(/</g, "&lt;")
      .replace(/>/g, "&gt;")
      .replace(/"/g, "&quot;");
  }

  function shortId(id) {
    if (!id) return "—";
    const s = String(id);
    return s.length > 10 ? s.slice(0, 8) + "…" : s;
  }

  function fmtTime(iso) {
    if (!iso) return "—";
    const d = new Date(iso);
    if (Number.isNaN(d.getTime())) return "—";
    return d.toLocaleTimeString([], { hour12: false });
  }

  function fmtCoord(lat, lng) {
    if (lat == null || lng == null) return "no location";
    return `${Number(lat).toFixed(4)}, ${Number(lng).toFixed(4)}`;
  }

  function fmtAgo(ms) {
    if (ms == null) return "never";
    const s = Math.floor(ms / 1000);
    if (s < 2) return "just now";
    if (s < 60) return `${s}s ago`;
    const m = Math.floor(s / 60);
    return `${m}m ${s % 60}s ago`;
  }

  function toast(message, kind = "") {
    const el = document.createElement("div");
    el.className = `toast ${kind ? "is-" + kind : ""}`;
    el.textContent = message;
    $("toast-root").appendChild(el);
    setTimeout(() => el.remove(), 3400);
  }

  function addLog(message) {
    const time = new Date().toLocaleTimeString([], { hour12: false });
    state.logs.unshift({ time, message });
    if (state.logs.length > 40) state.logs.pop();
    renderLog();
  }

  function renderLog() {
    const root = $("activity-log");
    if (state.logs.length === 0) {
      root.innerHTML = `<div class="log-empty">No events recorded in this session yet.</div>`;
      return;
    }
    root.innerHTML = state.logs
      .map(
        (e) =>
          `<div class="log-entry"><span class="log-time">${esc(e.time)}</span><span class="log-msg">${esc(e.message)}</span></div>`
      )
      .join("");
  }

  async function api(path, options = {}) {
    const headers = options.body ? { "Content-Type": "application/json", ...options.headers } : options.headers;
    const res = await fetch(path, { ...options, headers });
    if (!res.ok) {
      let msg = `HTTP ${res.status}`;
      try {
        const data = await res.json();
        msg = data.message || data.error || msg;
      } catch (_) {}
      throw new Error(msg);
    }
    if (res.status === 204) return null;
    return res.json();
  }

  function diffEvents(orders, offers) {
    const nextOrders = new Map(orders.map((o) => [o.id, o]));
    const nextOffers = new Map(offers.map((f) => [f.id, f]));

    if (state.prevOrderMap && state.prevOfferMap) {
      for (const [id, o] of nextOrders) {
        const prev = state.prevOrderMap.get(id);
        if (!prev) {
          addLog(`Order ${shortId(id)} created (${o.status})`);
        } else {
          if (prev.status !== o.status) {
            addLog(`Order ${shortId(id)} transitioned ${prev.status} → ${o.status}`);
          }
          if (!prev.rider_id && o.rider_id) {
            addLog(`Order ${shortId(id)} assigned to rider ${shortId(o.rider_id)}`);
          }
        }
      }
      for (const [id, f] of nextOffers) {
        const prev = state.prevOfferMap.get(id);
        if (!prev) {
          addLog(`Offer ${shortId(id)} dispatched to rider ${shortId(f.rider_id)} for order ${shortId(f.order_id)}`);
        } else if (prev.status !== f.status) {
          addLog(`Offer ${shortId(id)} status ${prev.status} → ${f.status}`);
        }
      }
    } else if (orders.length > 0 || offers.length > 0) {
      addLog(`Connected — synced ${orders.length} order(s) and ${offers.length} offer(s)`);
    } else {
      addLog("Connected — database is clean and ready");
    }

    state.prevOrderMap = nextOrders;
    state.prevOfferMap = nextOffers;
  }

  async function refresh() {
    try {
      const [status, riders, orders, offers] = await Promise.all([
        api("/status"),
        api("/riders"),
        api("/orders"),
        api("/offers"),
      ]);
      state.status = status;
      state.riders = riders;
      state.orders = orders;
      state.offers = offers;
      state.fetchedAtMs = Date.now();

      diffEvents(orders, offers);
      renderAll();
      $("last-updated").textContent = `Last updated: ${new Date().toLocaleTimeString([], { hour12: false })}`;
    } catch (err) {
      const pill = $("overall-pill");
      pill.className = "status-pill is-error";
      $("overall-label").textContent = "Disconnected";
      $("dot-api").className = "dot is-down";
      $("meta-api").textContent = "unreachable";
    }
  }

  function renderAll() {
    renderStatus();
    renderOrders();
    renderOffers();
    renderRiders();
  }

  function renderStatus() {
    const s = state.status;
    if (!s) return;

    const pill = $("overall-pill");
    const ok = s.status === "ok";
    pill.className = `status-pill ${ok ? "is-ok" : "is-degraded"}`;
    $("overall-label").textContent = ok ? "All Systems Operational" : "Degraded";

    const apiSvc = s.services?.api;
    const pgSvc = s.services?.postgres;
    const rdSvc = s.services?.redis;

    $("dot-api").className = `dot ${apiSvc?.ok ? "is-up" : "is-down"}`;
    $("meta-api").textContent = apiSvc?.ok ? "up" : "down";

    $("dot-pg").className = `dot ${pgSvc?.ok ? "is-up" : "is-down"}`;
    $("meta-pg").textContent = pgSvc?.ok ? `${pgSvc.latencyMs} ms` : "down";

    $("dot-redis").className = `dot ${rdSvc?.ok ? "is-up" : "is-down"}`;
    $("meta-redis").textContent = rdSvc?.ok ? `${rdSvc.latencyMs} ms` : "down";

    const c = s.counts || {};
    $("kpi-riders-online").textContent = c.ridersOnline ?? 0;
    $("kpi-riders-total").textContent = c.ridersTotal ?? 0;
    const capTotal = c.capacityTotal ?? 0;
    const capReserved = c.capacityReserved ?? 0;
    $("kpi-cap-reserved").textContent = capReserved;
    $("kpi-cap-total").textContent = capTotal;
    const pct = capTotal > 0 ? Math.min(100, Math.round((capReserved / capTotal) * 100)) : 0;
    $("bar-capacity").style.width = `${pct}%`;

    $("kpi-orders-total").textContent = c.ordersTotal ?? 0;
    $("kpi-orders-waiting").textContent = c.ordersWaiting ?? 0;
    $("kpi-orders-assigned").textContent = c.ordersAssigned ?? 0;
    $("kpi-orders-placed").textContent = c.ordersPlaced ?? 0;

    $("kpi-offers-pending").textContent = c.offersPending ?? 0;
    $("kpi-offers-accepted").textContent = c.offersAccepted ?? 0;
    $("kpi-offers-expired").textContent = c.offersExpired ?? 0;

    $("kpi-outbox-pending").textContent = c.outboxUnpublished ?? 0;
    $("kpi-stream-len").textContent = s.stream?.length ?? 0;
    $("kpi-stream-lag").textContent = s.stream?.lag ?? 0;
    $("kpi-stream-pending").textContent = s.stream?.pending ?? 0;

    $("stage-placed").textContent = c.ordersPlaced ?? 0;
    $("stage-waiting").textContent = c.ordersWaiting ?? 0;
    $("stage-outbox").textContent = c.outboxUnpublished ?? 0;
    $("stage-stream").textContent = s.stream?.length ?? 0;
    $("stage-pending").textContent = c.offersPending ?? 0;
    $("stage-accepted").textContent = c.offersAccepted ?? 0;

    const cfg = s.config || {};
    $("pipeline-config").textContent =
      `Radius: ${cfg.radiusKm ?? "—"} km · Offer TTL: ${cfg.offerSeconds ?? "—"} s · Stale: ${cfg.staleSeconds ?? "—"} s`;

    $("badge-offers").textContent = c.offersPending ?? 0;
    $("badge-riders").textContent = c.ridersOnline ?? 0;
  }

  function renderOrders() {
    const root = $("orders-list");
    const filtered = state.orders.filter((o) => {
      if (state.orderFilter === "waiting") return o.status === "READY" && !o.rider_id;
      if (state.orderFilter === "assigned") return Boolean(o.rider_id);
      if (state.orderFilter === "placed") return o.status === "PLACED";
      return true;
    });

    if (filtered.length === 0) {
      root.innerHTML = `
        <div class="empty-state">
          <strong>${state.orders.length === 0 ? "No orders yet" : "No orders match this filter"}</strong>
          <span>${state.orders.length === 0 ? "Click “Run Live Demo” above to watch a rider receive and match a live dispatch order." : "Switch tabs or create a new order."}</span>
          ${state.orders.length === 0 ? `<button class="btn btn-primary btn-sm" type="button" data-action="demo">Run Live Demo</button>` : ""}
        </div>`;
      return;
    }

    root.innerHTML = filtered
      .map((o) => {
        let badgeClass = "badge-placed";
        let badgeLabel = o.status;
        if (o.rider_id) {
          badgeClass = "badge-assigned";
          badgeLabel = "ASSIGNED";
        } else if (o.status === "READY") {
          badgeClass = "badge-ready";
          badgeLabel = o.pending_offer_id ? "OFFERED" : "WAITING";
        }

        const markReadyBtn =
          o.status === "PLACED"
            ? `<button class="btn btn-primary btn-sm" type="button" data-action="mark-ready" data-id="${esc(o.id)}">Mark Ready</button>`
            : "";

        return `
          <div class="item-card">
            <div class="item-top">
              <span class="item-id" title="${esc(o.id)}">Order ${esc(shortId(o.id))}</span>
              <span class="badge ${badgeClass}">${esc(badgeLabel)}</span>
            </div>
            <div class="item-meta">
              <span>Pickup: ${esc(fmtCoord(o.pickup_lat, o.pickup_lng))}</span>
              <span>Rider: <strong class="mono">${o.rider_id ? esc(shortId(o.rider_id)) : "unassigned"}</strong></span>
            </div>
            <div class="item-meta">
              <span>Last dispatch: ${esc(fmtTime(o.last_dispatch_at))}</span>
              <div class="item-actions">
                ${markReadyBtn}
              </div>
            </div>
          </div>`;
      })
      .join("");
  }

  function renderOffers() {
    const root = $("side-offers");
    if (state.offers.length === 0) {
      root.innerHTML = `
        <div class="empty-state">
          <strong>No offers yet</strong>
          <span>When an order is marked READY and an online rider is nearby, the worker creates an offer here.</span>
        </div>`;
      return;
    }

    const elapsedSec = Math.max(0, (Date.now() - state.fetchedAtMs) / 1000);

    root.innerHTML = state.offers
      .map((f) => {
        const isPending = f.status === "PENDING";
        const total = Number(f.total_seconds) || 30;
        const remaining = isPending ? Math.max(0, Number(f.seconds_remaining) - elapsedSec) : 0;
        const pct = total > 0 ? Math.min(100, (remaining / total) * 100) : 0;
        const urgent = remaining < 8;
        const badgeClass = `badge-${String(f.status || "").toLowerCase()}`;

        const countdownHtml = isPending
          ? `<div class="countdown-wrap" data-offer-id="${esc(f.id)}">
               <div class="countdown-track">
                 <div class="countdown-fill ${urgent ? "is-urgent" : ""}" style="width:${pct.toFixed(1)}%"></div>
               </div>
               <span class="countdown-label ${urgent ? "is-urgent" : ""}">${Math.ceil(remaining)}s</span>
             </div>`
          : "";

        const acceptBtn = isPending
          ? `<button class="btn btn-dark btn-sm" type="button" data-action="accept-offer" data-id="${esc(f.id)}" data-rider-id="${esc(f.rider_id)}">Accept</button>`
          : "";

        return `
          <div class="item-card">
            <div class="item-top">
              <span class="item-id" title="${esc(f.id)}">Offer ${esc(shortId(f.id))}</span>
              <span class="badge ${badgeClass}">${esc(f.status)}</span>
            </div>
            <div class="item-meta">
              <span>Order <strong class="mono">${esc(shortId(f.order_id))}</strong></span>
              <span>Rider <strong class="mono">${esc(shortId(f.rider_id))}</strong></span>
            </div>
            ${countdownHtml}
            <div class="item-meta">
              <span>Created ${esc(fmtTime(f.created_at))}</span>
              <div class="item-actions">${acceptBtn}</div>
            </div>
          </div>`;
      })
      .join("");
  }

  function renderRiders() {
    const root = $("side-riders");
    if (state.riders.length === 0) {
      root.innerHTML = `
        <div class="empty-state">
          <strong>No riders registered</strong>
          <span>Use the “+ Create” tab or click “Run Live Demo” to add an online rider.</span>
        </div>`;
      return;
    }

    root.innerHTML = state.riders
      .map((r) => {
        const cap = Number(r.capacity) || 1;
        const res = Number(r.reserved) || 0;
        const pct = Math.min(100, Math.round((res / cap) * 100));
        const lat = r.lat ?? 12.9716;
        const lng = r.lng ?? 77.5946;

        return `
          <div class="item-card">
            <div class="item-top">
              <span class="item-id" title="${esc(r.id)}">Rider ${esc(shortId(r.id))}</span>
              <span class="badge ${r.online ? "badge-online" : "badge-offline"}">${r.online ? "ONLINE" : "OFFLINE"}</span>
            </div>
            <div class="item-meta">
              <span>${esc(fmtCoord(r.lat, r.lng))}</span>
              <span>Seen: ${esc(fmtAgo(r.lastSeenAgoMs))}</span>
            </div>
            <div class="progress-wrap">
              <div class="progress-track">
                <div class="progress-fill" style="width:${pct}%"></div>
              </div>
              <div class="item-meta">
                <span>Capacity: <strong>${res}/${cap}</strong> reserved</span>
                <button class="btn btn-sm" type="button" data-action="ping-rider" data-id="${esc(r.id)}" data-lat="${esc(lat)}" data-lng="${esc(lng)}">Ping Location</button>
              </div>
            </div>
          </div>`;
      })
      .join("");
  }

  async function runLiveDemo() {
    const btn = $("btn-demo");
    btn.disabled = true;
    btn.textContent = "Running…";
    try {
      const lat = 12.9716 + (Math.random() - 0.5) * 0.01;
      const lng = 77.5946 + (Math.random() - 0.5) * 0.01;
      const rider = await api("/riders", { method: "POST", body: JSON.stringify({ capacity: 2 }) });
      await api(`/riders/${rider.id}/location`, { method: "PUT", body: JSON.stringify({ lat, lng }) });
      const order = await api("/orders", {
        method: "POST",
        body: JSON.stringify({ pickupLat: lat, pickupLng: lng }),
      });
      await api(`/orders/${order.id}/ready`, { method: "POST" });
      switchSideTab("offers");
      toast(`Demo started — order ${shortId(order.id)} dispatched!`, "success");
      await refresh();
      setTimeout(refresh, 450);
    } catch (err) {
      toast(`Demo failed: ${err.message}`, "error");
    } finally {
      btn.disabled = false;
      btn.textContent = "Run Live Demo";
    }
  }

  function switchSideTab(tabName) {
    state.sideTab = tabName;
    document.querySelectorAll("[data-side-tab]").forEach((b) => {
      b.classList.toggle("is-active", b.dataset.sideTab === tabName);
    });
    $("side-offers").classList.toggle("is-hidden", tabName !== "offers");
    $("side-riders").classList.toggle("is-hidden", tabName !== "riders");
    $("side-create").classList.toggle("is-hidden", tabName !== "create");
  }

  function startTimers() {
    stopTimers();
    state.pollTimer = setInterval(() => {
      if (state.live) refresh();
    }, POLL_MS);
    state.tickTimer = setInterval(() => {
      if (state.sideTab === "offers" && state.offers.some((f) => f.status === "PENDING")) {
        renderOffers();
      }
    }, 250);
  }

  function stopTimers() {
    if (state.pollTimer) clearInterval(state.pollTimer);
    if (state.tickTimer) clearInterval(state.tickTimer);
  }

  // Event bindings
  $("btn-toggle-live").addEventListener("click", () => {
    state.live = !state.live;
    $("btn-toggle-live").classList.toggle("btn-paused", !state.live);
    $("live-btn-label").textContent = state.live ? "Live · 1.5s" : "Paused";
  });

  $("btn-refresh").addEventListener("click", () => refresh());
  $("btn-demo").addEventListener("click", () => runLiveDemo());
  $("btn-clear-log").addEventListener("click", () => {
    state.logs = [];
    renderLog();
  });

  document.querySelectorAll("[data-order-filter]").forEach((btn) => {
    btn.addEventListener("click", () => {
      state.orderFilter = btn.dataset.orderFilter;
      document.querySelectorAll("[data-order-filter]").forEach((b) => b.classList.toggle("is-active", b === btn));
      renderOrders();
    });
  });

  document.querySelectorAll("[data-side-tab]").forEach((btn) => {
    btn.addEventListener("click", () => switchSideTab(btn.dataset.sideTab));
  });

  $("rider-preset").addEventListener("change", (e) => {
    const [lat, lng] = e.target.value.split(",");
    $("rider-lat").value = lat;
    $("rider-lng").value = lng;
  });

  $("order-preset").addEventListener("change", (e) => {
    const [lat, lng] = e.target.value.split(",");
    $("order-lat").value = lat;
    $("order-lng").value = lng;
  });

  $("form-rider").addEventListener("submit", async (e) => {
    e.preventDefault();
    try {
      const capacity = Number($("rider-capacity").value);
      const lat = Number($("rider-lat").value);
      const lng = Number($("rider-lng").value);
      const rider = await api("/riders", { method: "POST", body: JSON.stringify({ capacity }) });
      await api(`/riders/${rider.id}/location`, { method: "PUT", body: JSON.stringify({ lat, lng }) });
      toast(`Rider ${shortId(rider.id)} is now online`, "success");
      switchSideTab("riders");
      refresh();
    } catch (err) {
      toast(err.message, "error");
    }
  });

  $("form-order").addEventListener("submit", async (e) => {
    e.preventDefault();
    try {
      const pickupLat = Number($("order-lat").value);
      const pickupLng = Number($("order-lng").value);
      const autoReady = $("order-auto-ready").checked;
      const order = await api("/orders", {
        method: "POST",
        body: JSON.stringify({ pickupLat, pickupLng }),
      });
      if (autoReady) {
        await api(`/orders/${order.id}/ready`, { method: "POST" });
        toast(`Order ${shortId(order.id)} marked READY for dispatch`, "success");
        switchSideTab("offers");
      } else {
        toast(`Order ${shortId(order.id)} placed`, "success");
      }
      refresh();
      setTimeout(refresh, 450);
    } catch (err) {
      toast(err.message, "error");
    }
  });

  document.body.addEventListener("click", async (e) => {
    const btn = e.target.closest("[data-action]");
    if (!btn) return;
    const action = btn.dataset.action;

    if (action === "demo") {
      runLiveDemo();
      return;
    }

    btn.disabled = true;
    try {
      if (action === "mark-ready") {
        await api(`/orders/${btn.dataset.id}/ready`, { method: "POST" });
        toast(`Order ${shortId(btn.dataset.id)} marked READY`, "success");
        switchSideTab("offers");
        await refresh();
        setTimeout(refresh, 450);
      } else if (action === "accept-offer") {
        await api(`/offers/${btn.dataset.id}/accept`, {
          method: "POST",
          body: JSON.stringify({ riderId: btn.dataset.riderId }),
        });
        toast(`Offer ${shortId(btn.dataset.id)} accepted!`, "success");
        await refresh();
      } else if (action === "ping-rider") {
        await api(`/riders/${btn.dataset.id}/location`, {
          method: "PUT",
          body: JSON.stringify({ lat: Number(btn.dataset.lat), lng: Number(btn.dataset.lng) }),
        });
        toast(`Pinged location for rider ${shortId(btn.dataset.id)}`, "success");
        await refresh();
      }
    } catch (err) {
      toast(err.message, "error");
      await refresh();
    } finally {
      btn.disabled = false;
    }
  });

  // Boot
  refresh();
  startTimers();
})();
