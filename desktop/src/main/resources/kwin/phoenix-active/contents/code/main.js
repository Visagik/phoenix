// Phoenix: сообщает приложению Phoenix, какое окно стало активным (KWin 6, Plasma на Wayland).
// Передаются только класс приложения (resourceClass) и номер процесса (pid). Заголовок окна не передаётся и не читается:
// в нём бывают названия страниц и переписок.
// Приёмник: сессионная шина, имя org.phoenix.Desktop, объект /Active, метод org.phoenix.Desktop.Active.Activated(s resourceClass, s pid).
// pid передаётся строкой: число JavaScript KWin может отправить как double, и метод (s, i) тогда не найдётся.
// Phoenix не запущен — вызов просто остаётся без ответа.
function report(window) {
    if (!window) {
        return;
    }
    callDBus("org.phoenix.Desktop", "/Active", "org.phoenix.Desktop.Active", "Activated",
             String(window.resourceClass), String(window.pid));
}

workspace.windowActivated.connect(report);
