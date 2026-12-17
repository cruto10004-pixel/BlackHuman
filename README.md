# BlackHuman

Мессенджер для Android с локальным сервером в Termux.

## Сервер (Termux)

    pkg update && pkg install python git
    git clone https://github.com/cruto10004-pixel/BlackHuman.git
    cd BlackHuman
    termux-wake-lock
    python server/server.py

## Сервер (Railway)

1. New Project → Deploy from GitHub repo → BlackHuman (сборка по `Dockerfile`).
2. Подключить к сервису Volume, Mount path `/data`.
3. Settings → Networking → Generate Domain.
4. В приложении указать `https://<домен>`.
5. Зарегистрировать нужные аккаунты и задать переменную `REGISTRATION=closed`.

## Приложение

GitHub → Actions → Build APK → последний запуск → Artifacts → `BlackHuman-apk`.
Скачать, распаковать, установить `app-debug.apk`.

Адрес сервера в приложении:
- тот же телефон, где Termux: `http://127.0.0.1:8080`
- другой телефон в той же Wi-Fi: `http://IP_телефона_с_сервером:8080`

## Ограничения

Это версия для разработки: трафик идёт по HTTP без шифрования.
Запускай только в своей сети и не открывай порт в интернет.
