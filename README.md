# KRYLOV — Music Tools

Android-приложение для загрузки лайков Яндекс Музыки и поиска альтернативных версий треков.

## Возможности

- Авторизация через OAuth Device Flow: пароль Яндекса не вводится в приложении.
- Загрузка списка «Мне нравится» постранично, с сохранением исходного порядка.
- Поиск похожих доступных треков в Яндекс Музыке.
- Поиск вручную в SoundCloud и выбор конкретной версии.
- Сохранение выбранной ссылки SoundCloud для каждого лайка.
- Встроенный официальный SoundCloud Widget.
- Очередь лайков с переходом к следующему сохранённому треку по завершении текущего.
- Если для следующего трека версия ещё не выбрана, приложение открывает поиск SoundCloud.

## Установка тестовой сборки

1. Открой вкладку Actions в GitHub.
2. Выбери последний успешный запуск workflow **Build Android APK**.
3. Внизу страницы скачай artifact `yandex-music-uncensored-debug`.
4. Распакуй архив и установи APK на Android.

## Важные ограничения

- SoundCloud воспроизводится официальным встроенным Widget, а не собственным ExoPlayer.
- Приложение не извлекает прямые аудиопотоки и не обходит DRM или ограничения сервисов.
- Яндекс API не сообщает, подвергнута ли запись цензуре. Поиск похожего трека не подтверждает, что версия нецензурированная, оригинальная или старая.
- Автоматический выбор старой оригинальной версии не гарантируется: найденную запись нужно проверить и выбрать вручную.
- Автопереход работает для следующих треков, для которых заранее сохранена ссылка SoundCloud. Иначе откроется поиск для ручного выбора.

## Сборка

GitHub Actions собирает debug APK при каждом push в `main` и публикует его как artifact.


## Version 0.11.0 hardening

The Android CI build applies a checked source-hardening patch before compilation:
- Ignore duplicate SoundCloud finish callbacks to prevent skipping queue entries.
- Accept only canonical HTTPS SoundCloud track permalinks in top-level navigation.
- Reuse one stable device ID for OAuth device authorization.
- Respect the OAuth `slow_down` response by increasing the polling interval.
- Clear stale player and match state when signing out or starting a new login.

The patch script aborts the build if an expected source block is missing or ambiguous.
