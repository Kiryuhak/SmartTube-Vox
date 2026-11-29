<div align="center">
  <img src="docs/images/smarttube-vox-hero.png" alt="SmartTube VOX — Видео, Голос, Перевод" width="760">
</div>

# SmartTube VOX

<p align="center">
  <strong>SmartTube VOX — клиент YouTube без рекламы для телевизоров и ТВ-приставок на Android TV и Google TV со встроенным нейросетевым закадровым переводом на русский язык и управлением с пульта ДУ.</strong>
</p>

<p align="center">
  <a href="https://github.com/Kiryuhak/SmartTube-Vox/releases/latest"><strong>📥 Скачать актуальный релиз</strong></a> ·
  <a href="CHANGELOG.md">📋 История изменений</a> ·
  <a href="https://github.com/Kiryuhak/SmartTube-Vox/issues">❓ Сообщить об ошибке</a>
</p>

<p align="center">
  <img src="https://img.shields.io/badge/%D0%A1%D0%B5%D1%80%D0%B8%D1%8F-32.83--vox.13-success" alt="Серия 32.83-vox.13">
  <img src="https://img.shields.io/badge/%D0%9F%D0%BB%D0%B0%D1%82%D1%84%D0%BE%D1%80%D0%BC%D0%B0-Android%20TV%20%7C%20Google%20TV-blue" alt="Платформа Android TV | Google TV">
  <a href="https://github.com/Kiryuhak/SmartTube-Vox/actions/workflows/CI.yml"><img src="https://img.shields.io/github/actions/workflow/status/Kiryuhak/SmartTube-Vox/CI.yml?branch=main&amp;label=%D0%9F%D1%80%D0%BE%D0%B2%D0%B5%D1%80%D0%BA%D0%B8" alt="Статус проверок"></a>
  <a href="LICENSE"><img src="https://img.shields.io/github/license/Kiryuhak/SmartTube-Vox?label=%D0%9B%D0%B8%D1%86%D0%B5%D0%BD%D0%B7%D0%B8%D1%8F" alt="Лицензия"></a>
</p>

---

## Чем SmartTube VOX отличается от оригинального SmartTube

Оригинальный [SmartTube](https://github.com/yuliskov/SmartTube) — популярный плеер YouTube для ТВ без рекламы. **SmartTube VOX** добавляет:

1. **Встроенный голосовой перевод (VOT):** закадровый перевод иностранных видеороликов на русский язык прямо в плеере без внешних плагинов.
2. **Классический и адаптивный баланс звука:** автоматическое приглушение оригинальной дорожки во время речи переводчика и корректное восстановление громкости при выключении перевода.
3. **Удобный HUD и управление с пульта (D-Pad):** компактная индикация прогресса перевода, быстрый возврат по кнопке «Назад», поддержка AFR и фонового воспроизведения.
4. **Безопасное обновление (OTA):** раздельные каналы `Stable` и `Beta`, проверка SHA-256 и цифровой подписи перед установкой обновления.
5. **Параллельная установка:** собственный пакет `io.github.kiryuhak.smarttubevot.stable` не заменяет оригинальный SmartTube.

> [!NOTE]
> Приложение разработано **только для Android TV, Google TV и ТВ-приставок** с управлением с пульта ДУ. Сборка и адаптация под сенсорные экраны смартфонов и планшетов не поддерживаются.

---

## Скриншот интерфейса

<div align="center">
  <img src="docs/images/smarttube-vox-player.png" alt="Интерфейс плеера SmartTube VOX" width="760">
</div>

---

## Загрузка и выбор APK

Актуальные сборки публикуются на странице [GitHub Releases](https://github.com/Kiryuhak/SmartTube-Vox/releases/latest). Выберите **один** файл под процессор вашего ТВ:

| Файл APK | Архитектура | Когда выбирать |
| :--- | :--- | :--- |
| `SmartTube_vot_..._universal.apk` | `armeabi-v7a` + `arm64-v8a` + `x86` | Если вы не уверены в архитектуре процессора ТВ |
| `SmartTube_vot_..._armeabi-v7a.apk` | 32-bit ARM | Большинство телевизоров и приставок (TCL, Xiaomi Mi Box/Stick и др.) |
| `SmartTube_vot_..._arm64-v8a.apk` | 64-bit ARM | Мощные 64-битные приставки (Nvidia Shield TV и др.) |
| `SmartTube_vot_..._x86.apk` | x86 (32-bit) | Эмуляторы и редкие x86-устройства (`x86_64` не выпускается) |

### Установка и обновление
1. Скачайте APK с [GitHub Releases](https://github.com/Kiryuhak/SmartTube-Vox/releases/latest) на флешку или через приложение *Downloader* на ТВ.
2. Установите файл поверх предыдущей версии SmartTube VOX (не удаляйте совместимую предыдущую версию; при совпадении оригинальной подписи настройки должны сохраниться; перед обновлением рекомендуется сделать резервную копию в **Настройки → Резервное копирование и восстановление**).
3. Если ранее стояла сборка с другой подписью, обновление поверх неё может быть невозможно. Не удаляйте приложение без резервной копии и осознанного решения: удаление стирает локальные настройки и данные аккаунтов.

---

## Голосовой перевод и каналы обновлений
- **Включение перевода:** откройте панель управления плеера (стрелка вниз) и нажмите кнопку **Перевод**.
- **Канал Stable:** проверенные релизы; отправка диагностического отчёта возможна только вручную по желанию пользователя.
- **Канал Beta:** предварительные сборки; может использоваться автоматическая диагностика в соответствии с настройками приложения.
- **Ограничения:** на слабых ТВ-чипсетах возможны ограничения при воспроизведении 4K AV1/VP9; сохранение аккаунта при обновлении и поведение системного установщика зависят от конкретной прошивки ТВ.

---

## Конфиденциальность и диагностика
- В диагностические отчёты **не включаются** названия просмотренных видео, поисковые запросы, URL, пароли и токены.
- Псевдонимный идентификатор установки используется исключительно для технической агрегации сбоев; политика хранения записей в рабочей базе — 30 дней.

---

## Для разработчиков и лицензия
- Соответствующий исходный код GPLv3: [VOX 13 (2483021)](https://github.com/Kiryuhak/SmartTube-Vox/releases/download/v32.83-vox.13/SmartTube-VOX-32.83-vox.13-2483021-complete-source.zip) и [VOX 12 (2483020)](https://github.com/Kiryuhak/SmartTube-Vox/releases/download/v32.83-vox.12/SmartTube-VOX-32.83-vox.12-2483020-complete-source.zip).
- Документация проекта: [docs/BUILDING.md](docs/BUILDING.md).
- Основано на [SmartTube](https://github.com/yuliskov/SmartTube) (**yuliskov**) и технологиях закадрового перевода [voice-over-translation](https://github.com/ilyhalight/voice-over-translation) / [vsvoice/SmartTube](https://github.com/vsvoice/SmartTube).
- Лицензия: [LICENSE](LICENSE) (GPLv3 / MIT уведомления сохранены в `NOTICE`).
