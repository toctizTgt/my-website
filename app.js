(() => {
  const STORAGE_KEYS = {
    theme: "focusflow_theme",
    tasks: "focusflow_tasks",
    sessions: "focusflow_sessions",
    notes: "focusflow_notes",
  };

  // --- Theme ---
  const htmlEl = document.documentElement;
  const themeToggle = document.getElementById("themeToggle");
  const themeIcon = document.getElementById("themeIcon");

  function applyTheme(theme) {
    htmlEl.setAttribute("data-theme", theme);
    themeIcon.textContent = theme === "dark" ? "☀️" : "🌙";
    localStorage.setItem(STORAGE_KEYS.theme, theme);
  }

  applyTheme(localStorage.getItem(STORAGE_KEYS.theme) || "dark");
  themeToggle.addEventListener("click", () => {
    const next = htmlEl.getAttribute("data-theme") === "dark" ? "light" : "dark";
    applyTheme(next);
  });

  // --- Live Clock ---
  const liveClock = document.getElementById("liveClock");
  function updateClock() {
    const now = new Date();
    liveClock.textContent = now.toLocaleTimeString("vi-VN", { hour12: false });
  }
  updateClock();
  setInterval(updateClock, 1000);

  // --- Tasks ---
  const taskForm = document.getElementById("taskForm");
  const taskInput = document.getElementById("taskInput");
  const taskPriority = document.getElementById("taskPriority");
  const taskList = document.getElementById("taskList");
  const taskStats = document.getElementById("taskStats");
  const clearCompletedBtn = document.getElementById("clearCompletedBtn");
  const filterBtns = document.querySelectorAll(".filter-btn");

  let tasks = JSON.parse(localStorage.getItem(STORAGE_KEYS.tasks) || "[]");
  let currentFilter = "all";

  function saveTasks() {
    localStorage.setItem(STORAGE_KEYS.tasks, JSON.stringify(tasks));
  }

  function renderTasks() {
    const doneCount = tasks.filter((t) => t.done).length;
    taskStats.textContent = `${doneCount} / ${tasks.length} xong`;

    const visible = tasks.filter((t) => {
      if (currentFilter === "active") return !t.done;
      if (currentFilter === "completed") return t.done;
      return true;
    });

    taskList.innerHTML = "";
    if (visible.length === 0) {
      const empty = document.createElement("li");
      empty.className = "empty-state";
      empty.textContent = "Chưa có công việc nào trong mục này.";
      taskList.appendChild(empty);
      return;
    }

    visible.forEach((task) => {
      const li = document.createElement("li");
      li.className = `task-item${task.done ? " done" : ""}`;

      const checkbox = document.createElement("input");
      checkbox.type = "checkbox";
      checkbox.checked = task.done;
      checkbox.addEventListener("change", () => {
        task.done = checkbox.checked;
        saveTasks();
        renderTasks();
      });

      const dot = document.createElement("span");
      dot.className = `priority-dot priority-${task.priority}`;
      dot.title = `Ưu tiên: ${task.priority}`;

      const span = document.createElement("span");
      span.className = "task-text";
      span.textContent = task.text;

      const del = document.createElement("button");
      del.className = "delete-task";
      del.type = "button";
      del.textContent = "✕";
      del.ariaLabel = "Xoá công việc";
      del.addEventListener("click", () => {
        tasks = tasks.filter((t) => t.id !== task.id);
        saveTasks();
        renderTasks();
      });

      li.append(checkbox, dot, span, del);
      taskList.appendChild(li);
    });
  }

  taskForm.addEventListener("submit", (e) => {
    e.preventDefault();
    const text = taskInput.value.trim();
    if (!text) return;
    tasks.unshift({
      id: Date.now().toString(36) + Math.random().toString(36).slice(2, 6),
      text,
      priority: taskPriority.value,
      done: false,
    });
    taskInput.value = "";
    saveTasks();
    renderTasks();
  });

  clearCompletedBtn.addEventListener("click", () => {
    tasks = tasks.filter((t) => !t.done);
    saveTasks();
    renderTasks();
  });

  filterBtns.forEach((btn) => {
    btn.addEventListener("click", () => {
      filterBtns.forEach((b) => b.classList.remove("active"));
      btn.classList.add("active");
      currentFilter = btn.dataset.filter;
      renderTasks();
    });
  });

  renderTasks();

  // --- Pomodoro Timer ---
  const timerDisplay = document.getElementById("timerDisplay");
  const timerModeLabel = document.getElementById("timerModeLabel");
  const timerStartBtn = document.getElementById("timerStartBtn");
  const timerResetBtn = document.getElementById("timerResetBtn");
  const timerProgress = document.getElementById("timerProgress");
  const sessionCountEl = document.getElementById("sessionCount");
  const presetBtns = document.querySelectorAll(".preset-btn");

  const RING_CIRCUMFERENCE = 2 * Math.PI * 78;
  timerProgress.style.strokeDasharray = `${RING_CIRCUMFERENCE}`;

  let totalSeconds = 25 * 60;
  let remainingSeconds = totalSeconds;
  let timerMode = "focus";
  let timerInterval = null;
  let sessions = Number(localStorage.getItem(STORAGE_KEYS.sessions) || "0");
  sessionCountEl.textContent = `${sessions} phiên`;

  function playChime() {
    try {
      const ctx = new (window.AudioContext || window.webkitAudioContext)();
      const osc = ctx.createOscillator();
      const gain = ctx.createGain();
      osc.type = "sine";
      osc.frequency.setValueAtTime(660, ctx.currentTime);
      gain.gain.setValueAtTime(0.12, ctx.currentTime);
      gain.gain.exponentialRampToValueAtTime(0.001, ctx.currentTime + 0.7);
      osc.connect(gain);
      gain.connect(ctx.destination);
      osc.start();
      osc.stop(ctx.currentTime + 0.7);
    } catch (_) {
      // AudioContext unavailable or blocked
    }
  }

  function renderTimer() {
    const mins = String(Math.floor(remainingSeconds / 60)).padStart(2, "0");
    const secs = String(remainingSeconds % 60).padStart(2, "0");
    timerDisplay.textContent = `${mins}:${secs}`;
    const progress = totalSeconds > 0 ? remainingSeconds / totalSeconds : 0;
    timerProgress.style.strokeDashoffset = `${RING_CIRCUMFERENCE * (1 - progress)}`;
  }

  function stopTimer() {
    clearInterval(timerInterval);
    timerInterval = null;
    timerStartBtn.textContent = "Bắt đầu";
  }

  timerStartBtn.addEventListener("click", () => {
    if (timerInterval) {
      stopTimer();
      timerModeLabel.textContent = "Đang tạm dừng";
      return;
    }
    timerStartBtn.textContent = "Tạm dừng";
    timerModeLabel.textContent = timerMode === "focus" ? "Đang tập trung..." : "Đang nghỉ ngơi...";
    timerInterval = setInterval(() => {
      remainingSeconds -= 1;
      renderTimer();
      if (remainingSeconds <= 0) {
        stopTimer();
        playChime();
        if (timerMode === "focus") {
          sessions += 1;
          localStorage.setItem(STORAGE_KEYS.sessions, String(sessions));
          sessionCountEl.textContent = `${sessions} phiên`;
        }
        timerModeLabel.textContent = "Hoàn thành!";
      }
    }, 1000);
  });

  timerResetBtn.addEventListener("click", () => {
    stopTimer();
    remainingSeconds = totalSeconds;
    timerModeLabel.textContent = "Sẵn sàng";
    renderTimer();
  });

  presetBtns.forEach((btn) => {
    btn.addEventListener("click", () => {
      presetBtns.forEach((b) => b.classList.remove("active"));
      btn.classList.add("active");
      stopTimer();
      timerMode = btn.dataset.mode;
      totalSeconds = Number(btn.dataset.minutes) * 60;
      remainingSeconds = totalSeconds;
      timerModeLabel.textContent = timerMode === "focus" ? "Sẵn sàng tập trung" : "Sẵn sàng nghỉ ngơi";
      renderTimer();
    });
  });

  renderTimer();

  // --- Calculator ---
  const calcExprEl = document.getElementById("calcExpr");
  const calcValueEl = document.getElementById("calcValue");
  const calcHistoryEl = document.getElementById("calcHistory");
  const calcGrid = document.getElementById("calcGrid");

  let calcExpr = "";

  function evaluateExpression(raw) {
    const sanitized = raw.replace(/[^0-9+\-*/.%()]/g, "");
    if (!sanitized) return "0";
    // Handle percentage as /100
    const normalized = sanitized.replace(/(\d+(?:\.\d+)?)%/g, "($1/100)");
    const result = Function(`"use strict"; return (${normalized})`)();
    if (!Number.isFinite(result)) return "Lỗi";
    return String(Math.round(result * 1e9) / 1e9);
  }

  function updateCalcUI(displayValue) {
    calcExprEl.textContent = calcExpr || "\u00a0";
    calcValueEl.textContent = displayValue ?? (calcExpr || "0");
  }

  calcGrid.addEventListener("click", (e) => {
    const btn = e.target.closest("button");
    if (!btn) return;
    const action = btn.dataset.action;
    const val = btn.dataset.value;

    if (action === "clear") {
      calcExpr = "";
      updateCalcUI("0");
    } else if (action === "back") {
      calcExpr = calcExpr.slice(0, -1);
      updateCalcUI();
    } else if (action === "equals") {
      try {
        const res = evaluateExpression(calcExpr);
        calcHistoryEl.textContent = `${calcExpr || 0} = ${res}`;
        calcExpr = res === "Lỗi" ? "" : res;
        updateCalcUI(res);
      } catch {
        updateCalcUI("Lỗi");
        calcExpr = "";
      }
    } else if (val) {
      calcExpr += val;
      updateCalcUI();
    }
  });

  // --- Quick Notes ---
  const notesInput = document.getElementById("notesInput");
  const notesStatus = document.getElementById("notesStatus");
  notesInput.value = localStorage.getItem(STORAGE_KEYS.notes) || "";

  let noteSaveTimer = null;
  notesInput.addEventListener("input", () => {
    notesStatus.textContent = "Đang lưu...";
    clearTimeout(noteSaveTimer);
    noteSaveTimer = setTimeout(() => {
      localStorage.setItem(STORAGE_KEYS.notes, notesInput.value);
      notesStatus.textContent = "Đã lưu";
    }, 300);
  });
})();
