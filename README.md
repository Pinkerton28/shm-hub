<p align="center">
  <a href="https://raw.githubusercontent.com/Pinkerton28/shm-hub/main/media/SHM-Hub-1080p60.mp4">
    <picture>
      <source media="(prefers-reduced-motion: reduce)" srcset="media/shm-hub.jpg">
      <img src="media/shm-hub.webp" width="100%" alt="SHM Hub для Android. Обзор приложения за 30 секунд. Нажмите, чтобы скачать видео со звуком.">
    </picture>
  </a>
</p>

<h1 align="center"><img src="shm-hub.svg" width="38" align="absmiddle" alt=""> SHM Hub</h1>

<p align="center">
  Админка биллинга SHM для Android 8.0 и новее.<br>
  От поиска клиента до проверки платежа и статуса услуги прямо с телефона.
</p>

<p align="center">
  <a href="https://github.com/Pinkerton28/shm-hub/releases/download/v0.1.1/SHM-Hub-0.1.1.apk"><img src="media/download.svg" width="238" alt="Скачать SHM Hub 0.1.1 для Android, APK, 11,6 МБ"></a>
  &nbsp;
  <a href="https://raw.githubusercontent.com/Pinkerton28/shm-hub/main/media/SHM-Hub-1080p60.mp4"><img src="media/video.svg" width="238" alt="Скачать обзор со звуком, MP4, 1080p60, 30 секунд"></a>
</p>

<p align="center">
  <a href="https://github.com/Pinkerton28/shm-hub/releases">Все версии</a> ·
  <a href="https://github.com/Pinkerton28/shm-hub/tree/v0.1.1-source">Исходный код 0.1.1</a> ·
  <a href="#как-проверить-apk">Проверить APK</a> ·
  <a href="CHANGELOG.md">Что нового</a> ·
  <a href="https://github.com/Pinkerton28/shm-hub/issues/new">Сообщить об ошибке</a>
</p>

## Попробовать без сервера

Установите [APK](https://github.com/Pinkerton28/shm-hub/releases/latest) и нажмите **Открыть демо**. Найдите пользователя, откройте его профиль и посмотрите, какие услуги подключены. Данные в демо вымышленные. Для знакомства с приложением логин и пароль не нужны.

## Что можно делать с телефона

| Раздел | Возможности |
| :--- | :--- |
| **Пользователи** | Держать открытыми несколько профилей, переключаться между ними, управлять аккаунтами и правами групп. |
| **Платежи** | Находить платеж по его ID или по номеру пользователя, проверять списания и начислять бонусы. |
| **Услуги** | Смотреть связанные услуги, менять тариф, работать с каталогом и событиями. |
| **Задачи** | Проверять очередь, разбирать ошибки по журналу и повторять задания. |
| **Шаблоны** | Редактировать код с подсветкой, вставлять заготовки и сравнивать версии. |
| **Топология** | Прослеживать связи между событиями, шаблонами и серверами. На широком экране подробности открываются рядом со схемой. |
| **Аналитика** | Сравнивать пополнения и списания, смотреть динамику по дням и месяцам. |

## Подключить свою панель

1. Укажите HTTPS-адрес веб-админки SHM и нажмите **Подключиться**.
2. Если панель защищена Tinyauth, пройдите этот шаг, затем войдите в SHM.
3. Выберите разделы для загрузки на устройство. Этот шаг можно пропустить.
4. В **Меню → Настроить панель** закрепите четыре нужных раздела. Кнопка меню всегда остается справа.

> [!IMPORTANT]
> После подключения действия в приложении меняют данные на вашем сервере. Перед подтверждением проверьте пользователя, услугу и сумму.

## Как проверить APK

При каждом изменении `main` [GitHub Actions](https://github.com/Pinkerton28/shm-hub/actions/workflows/apk.yml) запускает тесты и собирает приложение без подписи. При ручном запуске можно указать тег уже опубликованной версии. Когда выходит релиз, отдельная задача скачивает опубликованный APK, проверяет сертификат и сравнивает содержимое с чистой сборкой. Закрытый ключ остается у автора.

**Версия 0.1.1** · [Исходники](https://github.com/Pinkerton28/shm-hub/tree/v0.1.1-source) · [Запуск проверки](https://github.com/Pinkerton28/shm-hub/actions/runs/50619592488) · [Отчет](verification/v0.1.1.txt) · [Подтверждение GitHub](https://github.com/Pinkerton28/shm-hub/attestations/84169846)

В выпуске 0.1.1 проверены 615 файлов и подпись приложения. Чтобы проверить свой файл, вычислите его SHA-256 и сравните с `release_sha256` в отчете. Для неподписанного APK указан другой хеш, `unsigned_sha256`.

<details>
<summary><strong>Команды для проверки</strong></summary>

В папке со скачанным файлом выполните одну из команд.

| Система | Команда |
| :--- | :--- |
| macOS | `shasum -a 256 SHM-Hub-0.1.1.apk` |
| Linux | `sha256sum SHM-Hub-0.1.1.apk` |
| Windows PowerShell | `Get-FileHash .\SHM-Hub-0.1.1.apk -Algorithm SHA256` |

Чтобы проверить происхождение самого отчета, используйте [GitHub CLI](https://cli.github.com/) из корня ветки `main`.

```sh
gh attestation verify verification/v0.1.1.txt \
  --repo Pinkerton28/shm-hub \
  --signer-workflow Pinkerton28/shm-hub/.github/workflows/apk.yml \
  --signer-digest 49b85fbbf7a69f37804f17e87d6e9b1dc0cefed1 \
  --deny-self-hosted-runners
```

Можно повторить сравнение локально. Понадобятся Python 3 и `apksigner` из Android SDK Build Tools. Запускайте команды из корня ветки `main`. Положите скачанный APK рядом с папкой проекта. Скрипт проверяет подпись и сравнивает каждый файл с вашей сборкой.

```sh
git fetch origin tag v0.1.1-source
work=$(mktemp -d)
git archive v0.1.1-source | tar -xf - -C "$work"
(cd "$work" && ./gradlew testDebugUnitTest assembleRelease)
python3 tools/verify_apk.py "$work/app/build/outputs/apk/release/app-release-unsigned.apk" ../SHM-Hub-0.1.1.apk
```

Собирать нужно из архива вне каталога Git. При обычной сборке из клона Gradle добавляет в APK сведения о локальном коммите, из-за чего сравнение не пройдет.

Сверяются имена и содержимое каждого файла внутри APK. В подписанной версии допускаются только три дополнительных файла подписи в `META-INF`. Отдельно проверяются подписи Android v2 и v3 и сертификат. Упаковка ZIP и блок подписи могут отличаться. Проверка подтверждает соответствие содержимого опубликованному коду, но сама по себе не оценивает безопасность кода.

</details>

## Исходный код и самостоятельная сборка

В ветке `main` находятся [код приложения](app/src/main/java/dev/pinkerton/shmhub), [тесты](app/src/test/java/dev/pinkerton/shmhub) и [руководство для разработчиков](DEVELOPMENT.md). Для сборки конкретного выпуска выберите его тег.

[Открыть код 0.1.1](https://github.com/Pinkerton28/shm-hub/tree/v0.1.1-source) · [Скачать исходники ZIP](https://github.com/Pinkerton28/shm-hub/archive/refs/tags/v0.1.1-source.zip)

Для версии 0.1.1 используйте тег `v0.1.1-source`. Архивы **Source code** на странице выпуска `v0.1.1` содержат только материалы страницы, поскольку исходники опубликованы позже.

Для сборки нужны Android SDK 37 и JDK 25. Укажите путь к SDK в `ANDROID_HOME` или откройте проект в Android Studio.

```sh
git clone --branch v0.1.1-source --single-branch https://github.com/Pinkerton28/shm-hub.git
mkdir shm-hub-0.1.1
git -C shm-hub archive HEAD | tar -xf - -C shm-hub-0.1.1
cd shm-hub-0.1.1
./gradlew testDebugUnitTest assembleRelease
```

Готовый файл находится в `app/build/outputs/apk/release/app-release-unsigned.apk`. Перед установкой [подпишите APK своим ключом](https://developer.android.com/studio/publish/app-signing). Для обновлений собственной сборки сохраняйте этот ключ. Сборку с другой подписью Android не установит поверх APK из релиза.

## Загрузка данных

В [версии 0.1.1](CHANGELOG.md) можно сохранить на устройстве списки из 13 разделов. По умолчанию выбраны главная со статистикой, профили, услуги пользователей, платежи и каталог. У каждого раздела видны ход загрузки, размер копии и время обновления.

В **Меню → Загрузка данных** можно изменить выбор, настроить интервал обновления, разрешить мобильную сеть или удалить копии. Если связь оборвется, останется последняя полностью загруженная версия раздела.

<details>
<summary><strong>Что доступно без подключения?</strong></summary>

В открытом сеансе можно просматривать сохраненные списки и сводку. Для проверки доступа при запуске, полных карточек, расширенных таблиц и операций с сервером нужен интернет. Копии зашифрованы и удаляются при выходе из аккаунта.

</details>

<details>
<summary><strong>Как обновить приложение?</strong></summary>

Скачайте APK из [последнего выпуска](https://github.com/Pinkerton28/shm-hub/releases/latest) и установите поверх предыдущей версии. Если Android сообщает о несовпадении подписи, проверьте источник файла. Сохраните установленное приложение до выяснения причины.

</details>

<details>
<summary><strong>Что делать, если какой-то раздел не работает?</strong></summary>

Проверьте права администратора и версию панели. Если проблема повторяется, [напишите мне](https://github.com/Pinkerton28/shm-hub/issues/new). Укажите модель телефона, версии Android, SHM и SHM Hub. Опишите, что нажали, чего ожидали и что произошло. Перед отправкой снимков скройте адрес панели, данные клиентов, пароли, коды и ключи.

</details>
