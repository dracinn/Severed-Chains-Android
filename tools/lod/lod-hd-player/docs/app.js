(function () {
  const scenes = {
    queenfury: {
      before: 'assets/queenfury-before.jpg',
      after: 'assets/queenfury-after.jpg',
      caption: 'Queen Fury Party (Cut 212) — 4K Overworld Native PS1 vs. HD Remaster'
    },
    'battle-dart-lavitz': {
      before: 'assets/battle-dart-lavitz-before.jpg',
      after: 'assets/battle-dart-lavitz-after.jpg',
      caption: 'Limestone Cave Battle (Dart & Lavitz) — 4K Native PS1 vs. HD Remaster'
    },
    'battle-cave-party': {
      before: 'assets/battle-cave-party-before.jpg',
      after: 'assets/battle-cave-party-after.jpg',
      caption: 'Limestone Cave Battle (Dart, Lavitz & Shana) — 4K Native PS1 vs. HD Remaster'
    },
    'battle-meru-dart-kongol': {
      before: 'assets/battle-meru-dart-kongol-before.jpg',
      after: 'assets/battle-meru-dart-kongol-after.jpg',
      caption: 'Battle Party (Meru, Dart & Kongol) — 4K Native PS1 vs. HD Remaster'
    },
    'battle-meru-closeup': {
      before: 'assets/battle-meru-closeup-before.jpg',
      after: 'assets/battle-meru-closeup-after.jpg',
      caption: 'Meru Battle Close-Up — 4K Native PS1 vs. HD Remaster'
    },
    'battle-arena-wide': {
      before: 'assets/battle-arena-wide-before.jpg',
      after: 'assets/battle-arena-wide-after.jpg',
      caption: 'Wide Battle Arena (Kongol, Dart & Meru) — 4K Native PS1 vs. HD Remaster'
    },
    albert: {
      before: 'assets/albert-before.jpg',
      after: 'assets/albert-after.jpg',
      caption: 'Albert Dialogue (Cut 11) — 4K Overworld Native PS1 vs. HD Remaster'
    }
  };

  const stage = document.getElementById('compareStage');
  const imgBefore = document.getElementById('imgBefore');
  const imgAfter = document.getElementById('imgAfter');
  const captionEl = document.getElementById('sceneCaption');
  const tabs = Array.from(document.querySelectorAll('.scene-tab'));
  const presets = Array.from(document.querySelectorAll('.preset-btn'));

  let currentPos = 50;
  let dragging = false;

  function setPos(pct) {
    currentPos = Math.max(0, Math.min(100, pct));
    stage.style.setProperty('--pos', currentPos.toFixed(2) + '%');
    stage.setAttribute('aria-valuenow', String(Math.round(currentPos)));
    presets.forEach(function (btn) {
      const target = Number(btn.getAttribute('data-pos'));
      btn.classList.toggle('active', Math.abs(currentPos - target) < 2);
    });
  }

  function updateFromClientX(clientX) {
    const rect = stage.getBoundingClientRect();
    if (rect.width <= 0) return;
    const pct = ((clientX - rect.left) / rect.width) * 100;
    setPos(pct);
  }

  stage.addEventListener('pointerdown', function (e) {
    dragging = true;
    stage.setPointerCapture(e.pointerId);
    updateFromClientX(e.clientX);
  });

  stage.addEventListener('pointermove', function (e) {
    if (!dragging) return;
    updateFromClientX(e.clientX);
  });

  function stopDrag() {
    dragging = false;
  }
  stage.addEventListener('pointerup', stopDrag);
  stage.addEventListener('pointercancel', stopDrag);

  stage.addEventListener('keydown', function (e) {
    const step = e.shiftKey ? 10 : 3;
    if (e.key === 'ArrowLeft') {
      e.preventDefault();
      setPos(currentPos - step);
    } else if (e.key === 'ArrowRight') {
      e.preventDefault();
      setPos(currentPos + step);
    } else if (e.key === 'Home') {
      e.preventDefault();
      setPos(0);
    } else if (e.key === 'End') {
      e.preventDefault();
      setPos(100);
    }
  });

  tabs.forEach(function (tab) {
    tab.addEventListener('click', function () {
      const key = tab.getAttribute('data-scene');
      const scene = scenes[key];
      if (!scene) return;
      tabs.forEach(function (t) {
        const active = t === tab;
        t.classList.toggle('active', active);
        t.setAttribute('aria-selected', active ? 'true' : 'false');
      });
      imgBefore.src = scene.before;
      imgAfter.src = scene.after;
      captionEl.textContent = scene.caption;
      setPos(50);
    });
  });

  presets.forEach(function (btn) {
    btn.addEventListener('click', function () {
      setPos(Number(btn.getAttribute('data-pos')));
    });
  });

  setPos(50);
})();
