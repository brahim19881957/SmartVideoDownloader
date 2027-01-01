# -*- coding: utf-8 -*-
"""Smart Video Downloader Pro V2.4.1 - desktop GUI (PySide6).

Arabic (RTL) / French / English (LTR), first-run language chooser,
live language switching from settings. Developer: الأستاذ إبراهيم الخليل
Downloads only content the user is authorized to save; no DRM bypass.
"""
import os
import subprocess
import sys
import threading
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

from PySide6.QtCore import Qt, QThread, QTimer, Signal, QSize, QUrl
from PySide6.QtGui import QIcon, QPixmap, QAction, QDesktopServices
from PySide6.QtWidgets import (
    QApplication, QMainWindow, QWidget, QVBoxLayout, QHBoxLayout, QLabel,
    QLineEdit, QPushButton, QComboBox, QTableWidget, QTableWidgetItem,
    QHeaderView, QProgressBar, QFileDialog, QMessageBox, QTabWidget,
    QSpinBox, QCheckBox, QMenu, QStatusBar, QFrame, QAbstractItemView,
    QDialog,
)

import core
from core import DownloadTask, JsonStore

QUALITY_HEIGHTS = [2160, 1440, 1080, 720, 480, 360, 240, 144]
QUALITY_SUFFIX = {2160: "2160p (4K)", 1440: "1440p (2K)", 1080: "1080p (Full HD)",
                  720: "720p (HD)", 480: "480p", 360: "360p", 240: "240p",
                  144: "144p"}

# Legacy V1.0 Arabic status texts stored in history -> status codes
LEGACY_STATUS = {"في الانتظار": core.STATUS_WAITING,
                 "جارٍ التحميل": core.STATUS_DOWNLOADING,
                 "متوقف مؤقتًا": core.STATUS_PAUSED,
                 "مكتمل": core.STATUS_DONE,
                 "خطأ": core.STATUS_ERROR}

DARK = """
QWidget{background:#0f172a;color:#e2e8f0;font-family:'Segoe UI',Tahoma;font-size:13px}
QLineEdit,QComboBox,QSpinBox{background:#1e293b;border:1px solid #334155;border-radius:8px;padding:7px}
QPushButton{background:#2563eb;color:white;border:none;border-radius:8px;padding:8px 16px;font-weight:bold}
QPushButton:hover{background:#1d4ed8} QPushButton:disabled{background:#475569}
QPushButton#accent{background:#059669} QPushButton#accent:hover{background:#047857}
QPushButton#ghost{background:#1e293b;border:1px solid #334155;color:#e2e8f0}
QPushButton#langChoice{font-size:17px;padding:14px;background:#1e293b;border:1px solid #334155;color:#e2e8f0}
QPushButton#langChoice:hover{background:#2563eb;color:white}
QTableWidget{background:#111c33;gridline-color:#26334d;border:1px solid #26334d;border-radius:8px}
QHeaderView::section{background:#1e3a5f;color:#fff;padding:6px;border:none;font-weight:bold}
QTabWidget::pane{border:1px solid #26334d;border-radius:8px}
QTabBar::tab{background:#1e293b;padding:8px 18px;border-radius:6px;margin:2px}
QTabBar::tab:selected{background:#2563eb;color:white}
QProgressBar{border:1px solid #334155;border-radius:6px;text-align:center;background:#1e293b}
QProgressBar::chunk{background:#22c55e;border-radius:5px}
QFrame#card{background:#16233d;border:1px solid #26334d;border-radius:12px}
QLabel#title{font-size:22px;font-weight:bold;color:#60a5fa}
QLabel#muted{color:#94a3b8}
"""
LIGHT = """
QWidget{background:#f1f5f9;color:#0f172a;font-family:'Segoe UI',Tahoma;font-size:13px}
QLineEdit,QComboBox,QSpinBox{background:white;border:1px solid #cbd5e1;border-radius:8px;padding:7px}
QPushButton{background:#2563eb;color:white;border:none;border-radius:8px;padding:8px 16px;font-weight:bold}
QPushButton:hover{background:#1d4ed8} QPushButton:disabled{background:#94a3b8}
QPushButton#accent{background:#059669} QPushButton#accent:hover{background:#047857}
QPushButton#ghost{background:white;border:1px solid #cbd5e1;color:#0f172a}
QPushButton#langChoice{font-size:17px;padding:14px;background:white;border:1px solid #cbd5e1;color:#0f172a}
QPushButton#langChoice:hover{background:#2563eb;color:white}
QTableWidget{background:white;gridline-color:#e2e8f0;border:1px solid #e2e8f0;border-radius:8px}
QHeaderView::section{background:#2563eb;color:white;padding:6px;border:none;font-weight:bold}
QTabWidget::pane{border:1px solid #e2e8f0;border-radius:8px}
QTabBar::tab{background:#e2e8f0;padding:8px 18px;border-radius:6px;margin:2px}
QTabBar::tab:selected{background:#2563eb;color:white}
QProgressBar{border:1px solid #cbd5e1;border-radius:6px;text-align:center;background:white}
QProgressBar::chunk{background:#22c55e;border-radius:5px}
QFrame#card{background:white;border:1px solid #e2e8f0;border-radius:12px}
QLabel#title{font-size:22px;font-weight:bold;color:#1d4ed8}
QLabel#muted{color:#64748b}
"""


def layout_direction(lang):
    return Qt.RightToLeft if lang in core.RTL_LANGUAGES else Qt.LeftToRight


class LanguageDialog(QDialog):
    """Professional first-run language chooser (العربية/Français/English)."""

    def __init__(self, parent=None):
        super().__init__(parent)
        self.choice = core.DEFAULT_LANGUAGE
        self.setWindowTitle(core.APP_NAME)
        self.setModal(True)
        self.setMinimumWidth(380)
        lay = QVBoxLayout(self)
        lay.setContentsMargins(28, 24, 28, 24)
        lay.setSpacing(12)
        icon = core.resource_path("assets", "icon.png")
        if icon.is_file():
            logo = QLabel()
            logo.setPixmap(QPixmap(str(icon)).scaled(
                72, 72, Qt.KeepAspectRatio, Qt.SmoothTransformation))
            logo.setAlignment(Qt.AlignCenter)
            lay.addWidget(logo)
        title = QLabel(core.APP_NAME)
        title.setObjectName("title")
        title.setAlignment(Qt.AlignCenter)
        lay.addWidget(title)
        # Trilingual heading so every user understands before choosing
        head = QLabel("اختر لغة البرنامج  •  Choisissez la langue  •  "
                      "Choose the language")
        head.setAlignment(Qt.AlignCenter)
        head.setWordWrap(True)
        head.setStyleSheet("font-size:15px;font-weight:bold")
        lay.addWidget(head)
        for code in ("ar", "fr", "en"):
            btn = QPushButton(core.LANGUAGES[code])
            btn.setObjectName("langChoice")
            btn.setMinimumHeight(52)
            btn.clicked.connect(lambda _=False, c=code: self._pick(c))
            lay.addWidget(btn)
        sub = QLabel("يمكنك تغيير اللغة لاحقًا من الإعدادات • "
                     "Modifiable plus tard dans les paramètres • "
                     "Changeable later in settings")
        sub.setObjectName("muted")
        sub.setAlignment(Qt.AlignCenter)
        sub.setWordWrap(True)
        lay.addWidget(sub)

    def _pick(self, code):
        self.choice = code
        self.accept()


class AnalyzeWorker(QThread):
    done = Signal(object)
    failed = Signal(str)

    def __init__(self, url, lang):
        super().__init__()
        self.url = url
        self.lang = lang

    def run(self):
        try:
            self.done.emit(core.analyze(self.url, lang=self.lang))
        except Exception as e:
            self.failed.emit(core.friendly_error(e, self.lang))


class DownloadWorker(QThread):
    updated = Signal(object)
    finished_task = Signal(object)

    def __init__(self, task, lang):
        super().__init__()
        self.task = task
        self.lang = lang
        self.cancelled = False

    def run(self):
        t = self.task
        t.status = core.STATUS_DOWNLOADING
        self.updated.emit(t)
        try:
            core.download(t, progress_cb=lambda _: self.updated.emit(t),
                          cancel_flag=lambda: self.cancelled, lang=self.lang)
            t.status = core.STATUS_DONE
            t.speed = 0
        except core.DownloadCancelled:
            t.status = core.STATUS_PAUSED
            t.speed = 0
        except Exception as e:
            t.status = core.STATUS_ERROR
            t.error = core.friendly_error(e, self.lang)
            t.speed = 0
        self.updated.emit(t)
        self.finished_task.emit(t)


class UpdateWorker(QThread):
    done = Signal(str)
    failed = Signal(str)

    def __init__(self, lang):
        super().__init__()
        self.lang = lang

    def run(self):
        try:
            latest = core.latest_ytdlp_version()
            self.done.emit(core.update_ytdlp(lang=self.lang) + "\n" +
                           core.tr("latest_version", self.lang, version=latest))
        except Exception as e:
            self.failed.emit(core.friendly_error(e, self.lang))


class MainWindow(QMainWindow):
    def __init__(self):
        super().__init__()
        self.settings = JsonStore("settings.json", {
            "folder": str(Path.home() / "Downloads"), "theme": "dark",
            "parallel": 3, "quality": 1080, "format": "MP4"})
        lang = self.settings.data.get("language")
        self.lang = lang if lang in core.LANGUAGES else core.DEFAULT_LANGUAGE
        self.setLayoutDirection(layout_direction(self.lang))
        self.setWindowTitle(f"{core.APP_NAME} V{core.APP_VERSION}")
        self.resize(1080, 720)
        self.setMinimumSize(860, 560)
        icon = core.resource_path("assets", "icon.png")
        if icon.is_file():
            self.setWindowIcon(QIcon(str(icon)))

        self.history = JsonStore("history.json", [])
        self.tasks = []          # DownloadTask list (queue tab)
        self.workers = {}        # id(task) -> DownloadWorker
        self.current_info = None
        self.analyze_worker = None
        self._heights = []
        self._last_analyzed_url = ""
        self._debounce = QTimer(self)
        self._debounce.setSingleShot(True)
        self._debounce.setInterval(300)
        self._debounce.timeout.connect(self._auto_analyze)

        self._build_ui()
        self._apply_theme(self.settings.data.get("theme", "dark"))
        self._retranslate()
        self._refresh_history()

    # ---------------------------------------------------------------- i18n
    def tr(self, key, **kwargs):
        return core.tr(key, self.lang, **kwargs)

    def _status_text(self, status):
        code = LEGACY_STATUS.get(status, status)
        return self.tr("status_" + code) if code in (
            core.STATUS_WAITING, core.STATUS_DOWNLOADING, core.STATUS_PAUSED,
            core.STATUS_DONE, core.STATUS_ERROR) else str(status)

    def _set_language(self, lang):
        if lang not in core.LANGUAGES or lang == self.lang:
            if lang in core.LANGUAGES:
                self.settings.data["language"] = lang
                self.settings.save()
            return
        self.lang = lang
        self.settings.data["language"] = lang
        self.settings.save()
        direction = layout_direction(lang)
        QApplication.instance().setLayoutDirection(direction)
        self.setLayoutDirection(direction)
        self._retranslate()

    def _retranslate(self):
        """Apply the current language to every visible string, live."""
        t = self.tr
        self.subtitle_lbl.setText(t("app_subtitle", version=core.APP_VERSION,
                                    developer=core.DEVELOPER))
        self._apply_theme_text()
        self.url_edit.setPlaceholderText(t("url_placeholder"))
        self.paste_btn.setText(t("paste"))
        self.analyze_btn.setText(t("analyze"))
        self._on_url_changed(self.url_edit.text())
        if not self.current_info:
            self.thumb_lbl.setText(t("thumbnail"))
            self.title_lbl.setText(t("no_analysis_yet"))
        self.quality_lbl.setText(t("quality"))
        self.format_lbl.setText(t("format"))
        self.playlist_check.setText(t("playlist_full"))
        self.download_btn.setText(t("add_to_queue"))
        self.folder_lbl.setText(t("save_folder"))
        self.folder_btn.setText(t("choose"))
        self.open_folder_btn.setText(t("open_folder"))
        self.tabs.setTabText(0, t("tab_queue"))
        self.tabs.setTabText(1, t("tab_history"))
        self.queue_table.setHorizontalHeaderLabels(
            [t(k) for k in ("col_title", "col_platform", "col_quality_format",
                            "col_size", "col_progress", "col_speed",
                            "col_eta", "col_status")])
        self.history_table.setHorizontalHeaderLabels(
            [t(k) for k in ("col_title", "col_platform", "col_format",
                            "col_status", "col_path")])
        for btn, key in self.queue_btns:
            btn.setText(t(key))
        self.parallel_lbl.setText(t("parallel_downloads"))
        self.clear_btn.setText(t("clear_history"))
        self.update_btn.setText(t("update_engine"))
        self.about_btn.setText(t("about"))
        self.note_lbl.setText(t("legal_note"))
        self.lang_lbl.setText(t("language"))
        self._fill_qualities(self._heights)
        for row, task in enumerate(self.tasks):
            self._render_task(row, task)
        self._refresh_history()
        self.statusBar().showMessage(t(
            "ready_status", version=core.ytdlp_version(self.lang),
            ffmpeg=t("ffmpeg_bundled") if core.find_ffmpeg()
            else t("ffmpeg_missing_short")))

    # ------------------------------------------------------------------ UI
    def _build_ui(self):
        central = QWidget()
        self.setCentralWidget(central)
        root = QVBoxLayout(central)
        root.setContentsMargins(14, 10, 14, 10)
        root.setSpacing(10)

        header = QHBoxLayout()
        logo = QLabel()
        icon = core.resource_path("assets", "icon.png")
        if icon.is_file():
            logo.setPixmap(QPixmap(str(icon)).scaled(
                52, 52, Qt.KeepAspectRatio, Qt.SmoothTransformation))
        titles = QVBoxLayout()
        title = QLabel("Smart Video Downloader Pro")
        title.setObjectName("title")
        self.subtitle_lbl = QLabel()
        self.subtitle_lbl.setObjectName("muted")
        titles.addWidget(title); titles.addWidget(self.subtitle_lbl)
        header.addWidget(logo); header.addLayout(titles); header.addStretch()
        self.lang_lbl = QLabel()
        self.lang_combo = QComboBox()
        for code in ("ar", "fr", "en"):
            self.lang_combo.addItem(core.LANGUAGES[code], code)
        self.lang_combo.setCurrentIndex(
            self.lang_combo.findData(self.lang))
        self.lang_combo.currentIndexChanged.connect(
            lambda _i: self._set_language(self.lang_combo.currentData()))
        header.addWidget(self.lang_lbl)
        header.addWidget(self.lang_combo)
        self.theme_btn = QPushButton()
        self.theme_btn.setObjectName("ghost")
        self.theme_btn.clicked.connect(self._toggle_theme)
        header.addWidget(self.theme_btn)
        root.addLayout(header)

        # URL card
        card = QFrame(); card.setObjectName("card")
        cl = QVBoxLayout(card)
        url_row = QHBoxLayout()
        self.url_edit = QLineEdit()
        self.url_edit.setLayoutDirection(Qt.LeftToRight)
        self.url_edit.textChanged.connect(self._on_url_changed)
        self.url_edit.returnPressed.connect(self._analyze)
        self.paste_btn = QPushButton()
        self.paste_btn.setObjectName("ghost")
        self.paste_btn.clicked.connect(self._paste)
        self.analyze_btn = QPushButton()
        self.analyze_btn.clicked.connect(self._analyze)
        url_row.addWidget(self.url_edit, 1)
        url_row.addWidget(self.paste_btn)
        url_row.addWidget(self.analyze_btn)
        cl.addLayout(url_row)
        self.platform_lbl = QLabel()
        self.platform_lbl.setObjectName("muted")
        cl.addWidget(self.platform_lbl)

        info_row = QHBoxLayout()
        self.thumb_lbl = QLabel()
        self.thumb_lbl.setFixedSize(168, 96)
        self.thumb_lbl.setAlignment(Qt.AlignCenter)
        info_col = QVBoxLayout()
        self.title_lbl = QLabel()
        self.title_lbl.setWordWrap(True)
        self.title_lbl.setStyleSheet("font-weight:bold;font-size:15px")
        self.meta_lbl = QLabel("")
        self.meta_lbl.setObjectName("muted")
        self.meta_lbl.setWordWrap(True)
        info_col.addWidget(self.title_lbl)
        info_col.addWidget(self.meta_lbl)
        info_col.addStretch()
        info_row.addWidget(self.thumb_lbl)
        info_row.addLayout(info_col, 1)
        cl.addLayout(info_row)

        opt_row = QHBoxLayout()
        self.quality_lbl = QLabel()
        opt_row.addWidget(self.quality_lbl)
        self.quality_combo = QComboBox()
        opt_row.addWidget(self.quality_combo)
        self.format_lbl = QLabel()
        opt_row.addWidget(self.format_lbl)
        self.format_combo = QComboBox()
        self.format_combo.addItems(["MP4", "MKV", "WEBM", "MP3"])
        self.format_combo.setCurrentText(self.settings.data.get("format", "MP4"))
        opt_row.addWidget(self.format_combo)
        self.playlist_check = QCheckBox()
        self.playlist_check.setChecked(True)
        opt_row.addWidget(self.playlist_check)
        opt_row.addStretch()
        self.download_btn = QPushButton()
        self.download_btn.setObjectName("accent")
        self.download_btn.clicked.connect(self._enqueue_current)
        opt_row.addWidget(self.download_btn)
        cl.addLayout(opt_row)

        folder_row = QHBoxLayout()
        self.folder_lbl = QLabel()
        folder_row.addWidget(self.folder_lbl)
        self.folder_edit = QLineEdit(self.settings.data["folder"])
        self.folder_edit.setLayoutDirection(Qt.LeftToRight)
        self.folder_btn = QPushButton()
        self.folder_btn.setObjectName("ghost")
        self.folder_btn.clicked.connect(self._choose_folder)
        self.open_folder_btn = QPushButton()
        self.open_folder_btn.setObjectName("ghost")
        self.open_folder_btn.clicked.connect(lambda: QDesktopServices.openUrl(
            QUrl.fromLocalFile(self.folder_edit.text())))
        folder_row.addWidget(self.folder_edit, 1)
        folder_row.addWidget(self.folder_btn)
        folder_row.addWidget(self.open_folder_btn)
        cl.addLayout(folder_row)
        root.addWidget(card)

        # Tabs: queue + history
        self.tabs = QTabWidget()
        queue_page = QWidget()
        ql = QVBoxLayout(queue_page)
        self.queue_table = self._make_table(8)
        self.queue_table.setContextMenuPolicy(Qt.CustomContextMenu)
        self.queue_table.customContextMenuRequested.connect(self._queue_menu)
        ql.addWidget(self.queue_table)
        qbtns = QHBoxLayout()
        self.queue_btns = []
        for key, fn in [("resume_selected", self._resume_selected),
                        ("pause_selected", self._pause_selected),
                        ("remove_selected", self._remove_selected),
                        ("open_file_location", self._open_selected_file)]:
            b = QPushButton(); b.setObjectName("ghost"); b.clicked.connect(fn)
            self.queue_btns.append((b, key))
            qbtns.addWidget(b)
        qbtns.addStretch()
        self.parallel_lbl = QLabel()
        qbtns.addWidget(self.parallel_lbl)
        self.parallel_spin = QSpinBox()
        self.parallel_spin.setRange(1, 8)
        self.parallel_spin.setValue(int(self.settings.data.get("parallel", 3)))
        qbtns.addWidget(self.parallel_spin)
        ql.addLayout(qbtns)
        self.tabs.addTab(queue_page, "")

        hist_page = QWidget()
        hl = QVBoxLayout(hist_page)
        self.history_table = self._make_table(5)
        hl.addWidget(self.history_table)
        self.clear_btn = QPushButton()
        self.clear_btn.setObjectName("ghost")
        self.clear_btn.clicked.connect(self._clear_history)
        hl.addWidget(self.clear_btn, alignment=Qt.AlignLeft)
        self.tabs.addTab(hist_page, "")
        root.addWidget(self.tabs, 1)

        bottom = QHBoxLayout()
        self.update_btn = QPushButton()
        self.update_btn.setObjectName("ghost")
        self.update_btn.clicked.connect(self._update_engine)
        self.about_btn = QPushButton()
        self.about_btn.setObjectName("ghost")
        self.about_btn.clicked.connect(self._about)
        bottom.addWidget(self.update_btn)
        bottom.addWidget(self.about_btn)
        bottom.addStretch()
        self.note_lbl = QLabel()
        self.note_lbl.setObjectName("muted")
        bottom.addWidget(self.note_lbl)
        root.addLayout(bottom)
        self.setStatusBar(QStatusBar())

    def _make_table(self, columns):
        table = QTableWidget(0, columns)
        table.setSelectionBehavior(QAbstractItemView.SelectRows)
        table.setEditTriggers(QAbstractItemView.NoEditTriggers)
        table.verticalHeader().setVisible(False)
        table.horizontalHeader().setSectionResizeMode(0, QHeaderView.Stretch)
        for i in range(1, columns):
            table.horizontalHeader().setSectionResizeMode(
                i, QHeaderView.ResizeToContents)
        return table

    # -------------------------------------------------------------- theme
    def _apply_theme_text(self):
        theme = self.settings.data.get("theme", "dark")
        self.theme_btn.setText(self.tr("theme_light") if theme == "dark"
                               else self.tr("theme_dark"))

    def _apply_theme(self, theme):
        self.settings.data["theme"] = theme
        self.settings.save()
        QApplication.instance().setStyleSheet(DARK if theme == "dark" else LIGHT)
        if hasattr(self, "theme_btn"):
            self._apply_theme_text()

    def _toggle_theme(self):
        cur = self.settings.data.get("theme", "dark")
        self._apply_theme("light" if cur == "dark" else "dark")

    # ------------------------------------------------------------ analyze
    def _paste(self):
        self.url_edit.setText(QApplication.clipboard().text().strip())

    def _on_url_changed(self, text):
        text = text.strip()
        if core.is_valid_url(text):
            _, name = core.detect_platform(text, self.lang)
            self.platform_lbl.setText(
                self.tr("platform_detected", name=name))
            if text != self._last_analyzed_url:
                self._debounce.start()
        else:
            self.platform_lbl.setText(self.tr("platform_none"))

    def _auto_analyze(self):
        url = self.url_edit.text().strip()
        if core.is_valid_url(url) and url != self._last_analyzed_url:
            self._analyze()

    def _analyze(self):
        url = self.url_edit.text().strip()
        if not core.is_valid_url(url):
            QMessageBox.warning(self, self.tr("invalid_url_title"),
                                self.tr("invalid_url_msg"))
            return
        self._last_analyzed_url = url
        self.title_lbl.setText(self.tr("fetching_fast"))
        self._fill_qualities([])  # Best + download ready instantly
        self.current_info = core.MediaInfo(url=url, title="", platform=core.detect_platform(url, self.lang)[1])
        self.meta_lbl.setText("")
        self.analyze_worker = AnalyzeWorker(url, self.lang)
        self.analyze_worker.done.connect(self._on_analyzed)
        self.analyze_worker.failed.connect(self._on_analyze_failed)
        self.analyze_worker.start()

    def _on_analyze_failed(self, msg):
        self._last_analyzed_url = ""
        self.title_lbl.setText(self.tr("analyze_failed_title"))
        QMessageBox.critical(self, self.tr("analyze_error_title"), msg)

    def _on_analyzed(self, info):
        if getattr(info, "fetched_in", 0):
            self.platform_lbl.setText(self.tr("fetched_in", seconds=f"{info.fetched_in:.1f}"))
        self.current_info = info
        self.title_lbl.setText(info.title)
        if info.is_playlist:
            meta = self.tr("playlist_meta", platform=info.platform,
                           count=len(info.entries))
            if info.uploader:
                meta += self.tr("channel_meta", uploader=info.uploader)
            self.meta_lbl.setText(meta)
            self._fill_qualities([])
        else:
            meta = self.tr("duration_meta", platform=info.platform,
                           duration=core.human_duration(info.duration))
            if info.uploader:
                meta += self.tr("channel_meta", uploader=info.uploader)
            if info.heights:
                meta += self.tr("qualities_meta", qualities="، ".join(
                    f"{h}p" for h in info.heights))
            self.meta_lbl.setText(meta)
            self._fill_qualities(info.heights)
        if info.thumbnail:
            threading.Thread(target=self._load_thumb,
                             args=(info.thumbnail,), daemon=True).start()

    def _load_thumb(self, url):
        try:
            import urllib.request
            req = urllib.request.Request(url, headers={"User-Agent": "Mozilla/5.0"})
            data = urllib.request.urlopen(req, timeout=15).read()
            pix = QPixmap()
            if pix.loadFromData(data):
                scaled = pix.scaled(168, 96, Qt.KeepAspectRatio,
                                    Qt.SmoothTransformation)
                # GUI update must happen on main thread
                from PySide6.QtCore import QMetaObject, Q_ARG
                QMetaObject.invokeMethod(self.thumb_lbl, "setPixmap",
                                         Qt.QueuedConnection, Q_ARG(QPixmap, scaled))
        except Exception:
            pass

    def _fill_qualities(self, heights):
        self._heights = list(heights or [])
        current = self.quality_combo.currentData()
        wanted = current if current is not None else int(
            self.settings.data.get("quality", 1080))
        self.quality_combo.clear()
        options = [0] + (self._heights or [2160, 1440, 1080, 720, 480, 360])
        for h in options:
            label = self.tr("quality_best") if h == 0 else \
                QUALITY_SUFFIX.get(h, f"{h}p")
            self.quality_combo.addItem(label, h)
        idx = self.quality_combo.findData(wanted)
        if idx < 0:  # nearest lower available
            lower = [h for h in options if 0 < h <= wanted]
            idx = self.quality_combo.findData(max(lower)) if lower else 0
        self.quality_combo.setCurrentIndex(max(idx, 0))

    # ------------------------------------------------------------- queue
    def _choose_folder(self):
        path = QFileDialog.getExistingDirectory(
            self, self.tr("choose_folder_title"), self.folder_edit.text())
        if path:
            self.folder_edit.setText(path)
            self.settings.data["folder"] = path
            self.settings.save()

    def _enqueue_current(self):
        url = self.url_edit.text().strip()
        if not core.is_valid_url(url):
            QMessageBox.warning(self, self.tr("invalid_url_title"),
                                self.tr("paste_url_first"))
            return
        if not core.find_ffmpeg():
            QMessageBox.critical(self, self.tr("ffmpeg_missing_title"),
                                 self.tr("ffmpeg_missing_msg"))
            return
        folder = self.folder_edit.text().strip() or str(Path.home() / "Downloads")
        height = self.quality_combo.currentData() or 0
        fmt = self.format_combo.currentText()
        self.settings.data.update({"folder": folder, "quality": height,
                                   "format": fmt,
                                   "parallel": self.parallel_spin.value()})
        self.settings.save()
        info = self.current_info
        _, platform = core.detect_platform(url, self.lang)
        if info and info.url == url and info.is_playlist and self.playlist_check.isChecked():
            for e in info.entries:
                self._add_task(DownloadTask(
                    url=e["url"], title=e["title"], height=height, fmt=fmt,
                    folder=folder, platform=platform))
            self.statusBar().showMessage(
                self.tr("playlist_added", count=len(info.entries)))
        else:
            title = info.title if info and info.url == url else url
            self._add_task(DownloadTask(url=url, title=title, height=height,
                                        fmt=fmt, folder=folder, platform=platform))
        self._pump_queue()

    def _add_task(self, task):
        self.tasks.append(task)
        row = self.queue_table.rowCount()
        self.queue_table.insertRow(row)
        bar = QProgressBar()
        bar.setRange(0, 100)
        self.queue_table.setCellWidget(row, 4, bar)
        self._render_task(row, task)

    def _render_task(self, row, task):
        q = self.tr("quality_best_short") if not task.height else f"{task.height}p"
        status = self._status_text(task.status)
        if LEGACY_STATUS.get(task.status, task.status) == core.STATUS_ERROR \
                and task.error:
            status += f": {task.error}"
        values = [task.title or task.url, task.platform, f"{q} / {task.fmt}",
                  core.human_size(task.size), None,
                  core.human_speed(task.speed, self.lang),
                  core.human_eta(task.eta), status]
        for col, val in enumerate(values):
            if val is None:
                bar = self.queue_table.cellWidget(row, col)
                if bar:
                    bar.setValue(int(task.percent))
                continue
            item = self.queue_table.item(row, col)
            if item is None:
                item = QTableWidgetItem()
                self.queue_table.setItem(row, col, item)
            item.setText(str(val))

    def _row_of(self, task):
        for i, t in enumerate(self.tasks):
            if t is task:
                return i
        return -1

    def _pump_queue(self):
        limit = self.parallel_spin.value()
        running = sum(1 for w in self.workers.values() if w.isRunning())
        for task in self.tasks:
            if running >= limit:
                break
            if task.status == core.STATUS_WAITING and id(task) not in self.workers:
                worker = DownloadWorker(task, self.lang)
                worker.updated.connect(self._on_task_updated)
                worker.finished_task.connect(self._on_task_finished)
                self.workers[id(task)] = worker
                worker.start()
                running += 1

    def _on_task_updated(self, task):
        row = self._row_of(task)
        if row >= 0:
            self._render_task(row, task)

    def _on_task_finished(self, task):
        self.workers.pop(id(task), None)
        if task.status in (core.STATUS_DONE, core.STATUS_ERROR):
            self.history.data.insert(0, task.to_history())
            self.history.data = self.history.data[:200]
            self.history.save()
            self._refresh_history()
        self._on_task_updated(task)
        self._pump_queue()

    def _selected_tasks(self):
        rows = sorted({i.row() for i in self.queue_table.selectedIndexes()})
        return [self.tasks[r] for r in rows if r < len(self.tasks)]

    def _pause_selected(self):
        for task in self._selected_tasks():
            worker = self.workers.get(id(task))
            if worker and worker.isRunning():
                worker.cancelled = True
            elif task.status == core.STATUS_WAITING:
                task.status = core.STATUS_PAUSED
                self._on_task_updated(task)

    def _resume_selected(self):
        for task in self._selected_tasks():
            if task.status in (core.STATUS_PAUSED, core.STATUS_ERROR):
                task.status = core.STATUS_WAITING
                task.error = ""
                self._on_task_updated(task)
        self._pump_queue()

    def _remove_selected(self):
        for task in self._selected_tasks():
            worker = self.workers.get(id(task))
            if worker and worker.isRunning():
                worker.cancelled = True
                worker.wait(3000)
            row = self._row_of(task)
            if row >= 0:
                self.queue_table.removeRow(row)
                self.tasks.pop(row)

    def _open_selected_file(self):
        for task in self._selected_tasks():
            if task.filepath and Path(task.filepath).exists():
                if sys.platform.startswith("win"):
                    subprocess.Popen(["explorer", "/select,", task.filepath])
                else:
                    QDesktopServices.openUrl(
                        QUrl.fromLocalFile(str(Path(task.filepath).parent)))
                return
        QMessageBox.information(self, self.tr("no_file_title"),
                                self.tr("no_file_msg"))

    def _queue_menu(self, pos):
        menu = QMenu(self)
        for key, fn in [("menu_resume", self._resume_selected),
                        ("menu_pause", self._pause_selected),
                        ("menu_remove", self._remove_selected),
                        ("open_file_location", self._open_selected_file)]:
            act = QAction(self.tr(key), self)
            act.triggered.connect(fn)
            menu.addAction(act)
        menu.exec(self.queue_table.viewport().mapToGlobal(pos))

    # ------------------------------------------------------------ history
    def _refresh_history(self):
        self.history_table.setRowCount(0)
        for h in self.history.data:
            row = self.history_table.rowCount()
            self.history_table.insertRow(row)
            vals = [h.get("title", ""), h.get("platform", ""), h.get("fmt", ""),
                    self._status_text(h.get("status", "")),
                    h.get("filepath", "") or h.get("error", "")]
            for col, val in enumerate(vals):
                self.history_table.setItem(row, col, QTableWidgetItem(str(val)))

    def _clear_history(self):
        self.history.data = []
        self.history.save()
        self._refresh_history()

    # --------------------------------------------------------------- misc
    def _update_engine(self):
        self.update_btn.setEnabled(False)
        self.statusBar().showMessage(self.tr("updating_engine"))
        self._upd = UpdateWorker(self.lang)
        self._upd.done.connect(lambda m: (self.update_btn.setEnabled(True),
                                          QMessageBox.information(
                                              self, self.tr("update_title"), m),
                                          self.statusBar().showMessage(
                                              self.tr("ready"))))
        self._upd.failed.connect(lambda m: (self.update_btn.setEnabled(True),
                                            QMessageBox.critical(
                                                self, self.tr("update_failed_title"), m)))
        self._upd.start()

    def _about(self):
        QMessageBox.about(
            self, self.tr("about_title"),
            self.tr("about_body", app=core.APP_NAME, version=core.APP_VERSION,
                    developer=core.DEVELOPER,
                    engine=core.ytdlp_version(self.lang)))

    def closeEvent(self, event):
        running = [w for w in self.workers.values() if w.isRunning()]
        if running:
            ans = QMessageBox.question(self, self.tr("close_title"),
                                       self.tr("close_msg"))
            if ans != QMessageBox.Yes:
                event.ignore()
                return
            for w in running:
                w.cancelled = True
        self.settings.data["parallel"] = self.parallel_spin.value()
        self.settings.save()
        event.accept()


def main():
    app = QApplication(sys.argv)
    app.setApplicationName(core.APP_NAME)
    settings = JsonStore("settings.json", {
        "folder": str(Path.home() / "Downloads"), "theme": "dark",
        "parallel": 3, "quality": 1080, "format": "MP4"})
    lang = settings.data.get("language")
    if lang not in core.LANGUAGES:
        # First run after install/update: professional language chooser.
        app.setStyleSheet(DARK if settings.data.get("theme", "dark") == "dark"
                          else LIGHT)
        dialog = LanguageDialog()
        dialog.exec()
        lang = dialog.choice
        settings.data["language"] = lang
        settings.save()
    app.setLayoutDirection(layout_direction(lang))
    win = MainWindow()
    win.setLayoutDirection(layout_direction(lang))
    win.show()
    sys.exit(app.exec())


if __name__ == "__main__":
    main()
