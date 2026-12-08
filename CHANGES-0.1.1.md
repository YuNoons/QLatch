# QLatch 0.1.1 — исправления логики томов, папок и файлов

## Сводка

Релиз устраняет системные ошибки в потоке «выбрать том / выбрать папку /
выбрать файл / скрытый том → зашифровать → сохранить в список → открыть»,
из-за которых пропадал вопрос об удалении исходной папки, в списке появлялись
пустые или не открывающиеся тома (в т.ч. с суффиксом `_encrypted`), а
повторное нажатие кнопок иногда не давало никакого эффекта.

## Найденные ошибки и их исправления

### 1. Устаревшая запись в базе томов (VolumeDatabase)
**Было:** при повторном создании тома по тому же пути `removeVolume(volume)`
удалял строку по НОВОМУ uuid — т.е. не удалял ничего. `saveVolume` после этого
возвращал `false`, и в списке оставалась старая запись со старым типом движка
(gocryptfs/CryFS) и старым отпечатковым хэшем пароля. Итог: свежесозданный том
`X_encrypted` открывался по неверному движку / неверному паролю — «ошибка при
повторном нажатии».
**Стало:** добавлен `VolumeDatabase.upsertVolume()` — обновляет существующую
запись (имя + скрытость), обновляет тип движка и очищает устаревший
отпечатковый хэш (он зашифрован старым паролем). Также добавлен
`removeVolumeByName()`.

### 2. «Создан, но не открылся» выдавался за успех (GocryptfsVolume)
**Было:** если gocryptfs создавал том, но не мог открыть сессию (результат -1),
`createAndOpenVolume` возвращал `true`. Том сохранялся в список, но импорт
пропускался и эксплорер не запускался — «пустой том в главном списке».
**Стало:** `createAndOpenVolume` возвращает Int-статус
(`CREATE_RESULT_FAILED` / `CREATE_RESULT_OPEN_FAILED` / id сессии). Случай
«создан, но не открылся» откатывается: недоделанный том удаляется с диска, в БД
не сохраняется, показывается понятная ошибка с приглашением повторить.
Аналогичный откат добавлен и для неудачного создания CryFS.

### 3. Экран выключался / приложение уходило в фон во время шифрования
**Было:** при `ACTION_SCREEN_OFF` (по умолчанию `lock_on_screen_lock=true`)
или уходе в фон (`usf_background=false`) вызывался `closeAll()` — корутина
импорта отменялась ПОСЕРЕДИНЕ задачи, и вся цепочка завершения умирала молча:
ни вопроса об удалении исходной папки, ни ошибки; в списке оставался
наполовину пустой том. Это была главная причина «пропадающего вопроса».
**Стало:** введён счётчик активных операций
(`VolumeManagerApp.beginVolumeOperation()/endVolumeOperation()`). Пока идёт
создание тома + первый импорт, авто-блокировка томов откладывается; как только
операция завершается, стандартные правила блокировки применяются немедленно
(в т.ч. если приложение уже в фоне).

### 4. Хрупкая цепочка завершения внутри фрагмента
**Было:** импорт, вопрос об удалении и предложение отправить ZIP выполнялись в
`lifecycleScope` фрагмента `CreateVolumeFragment`, а `onVolumeCreated` при
отсоединённом фрагменте молча возвращался (`activity as? AddVolumeActivity ?:
return`) — поток обрывался без каких-либо сообщений.
**Стало:** вся цепочка после создания тома перенесена в `AddVolumeActivity`
(`onVolumeCreated`): импорт папки/файла, вопрос об удалении оригинала,
предложение ZIP-передачи и запуск эксплорера живут на жизненном цикле
активити. Кнопка «назад» на время операции блокируется с подсказкой (отменить
можно из уведомления операции).

### 5. Краши и зависания файловой службы
**Было:** `FileOperationService.getCoroutineScope(volumeId)!!` и
`getEncryptedVolume()` бросали исключения в главном потоке службы, если том
успели закрыть до старта задачи (краш приложения); `suspendCoroutine` мог
никогда не возобновиться (вечное зависание UI).
**Стало:** задача, чей том закрылся, корректно возвращает ошибку
(«Том был заблокирован до начала операции»), без краша и зависания; запуск
задачи обёрнут в try-catch; добавлен колбэк `onTaskFinished`, который служба
гарантированно вызывает по завершении задачи — даже если ожидающая корутина
была отменена (это же освобождаетguard операции из п.3).

### 6. Дубли томов из-за разных написаний пути
**Было:** один и тот же том, выбранный как `/sdcard/X` и
`/storage/emulated/0/X`, сохранялся двумя записями; кнопка «Добавить и
открыть» при неудачном `saveVolume` ничего не делала (молчаливый no-op).
**Стало:** добавлен `PathUtils.isSamePath()` (сравнение с раскрытием
символьных ссылок); во всех сценариях выбора тома/папки/распаковки ZIP при
неудачном сохранении находится и открывается существующая запись, а если её
нет — показывается явная ошибка.

### 7. NPE-краши при открытии уже заблокированного тома
**Было:** `BaseExplorerActivity`, `FileViewerActivity`, `ExplorerActivity`
(выбор из другого тома) и `TemporaryFileProvider` делали `getVolume(id)!!` и
крашились, если том закрылся до старта экрана.
**Стало:** везде корректная обработка: сообщение «Том заблокирован» и
аккуратное завершение; в потоке создания тома `startExplorerWithVolume()`
при необходимости заново запрашивает пароль/отпечаток вместо падения.

### 8. Прочее
- Явная пред-проверка места создания тома: если папка назначения не пуста или
  уже содержит том — понятная ошибка вместо загадочного «Невозможно создать
  том» (в т.ч. гонка, когда имя `X_encrypted` заняли после выбора папки).
- Диалоги ошибок импорта больше не «проглатываются»: эксплорер запускается
  после нажатия «ОК» в диалоге, а не одновременно с ним.
- Удалён мёртвый метод `AddVolumeActivity.onVolumeAdded()`.
- Новые строки локализации (en + ru): `volume_locked`,
  `volume_closed_during_op`, `create_volume_open_failed`,
  `create_volume_target_not_empty`, `operation_in_progress_wait`.
- Версия поднята до 0.1.1 (versionCode 2).

## Изменённые файлы

- `app/src/main/java/sushi/hardcore/droidfs/VolumeDatabase.kt`
- `app/src/main/java/sushi/hardcore/droidfs/VolumeManagerApp.kt`
- `app/src/main/java/sushi/hardcore/droidfs/add_volume/AddVolumeActivity.kt`
- `app/src/main/java/sushi/hardcore/droidfs/add_volume/CreateVolumeFragment.kt`
- `app/src/main/java/sushi/hardcore/droidfs/add_volume/SelectFileFragment.kt`
- `app/src/main/java/sushi/hardcore/droidfs/add_volume/SelectFolderFragment.kt`
- `app/src/main/java/sushi/hardcore/droidfs/add_volume/SelectVolumeFragment.kt`
- `app/src/main/java/sushi/hardcore/droidfs/content_providers/TemporaryFileProvider.kt`
- `app/src/main/java/sushi/hardcore/droidfs/explorers/BaseExplorerActivity.kt`
- `app/src/main/java/sushi/hardcore/droidfs/explorers/ExplorerActivity.kt`
- `app/src/main/java/sushi/hardcore/droidfs/file_operations/FileOperationService.kt`
- `app/src/main/java/sushi/hardcore/droidfs/file_viewers/FileViewerActivity.kt`
- `app/src/main/java/sushi/hardcore/droidfs/filesystems/GocryptfsVolume.kt`
- `app/src/main/java/sushi/hardcore/droidfs/util/PathUtils.kt`
- `app/src/main/res/values/strings.xml`, `app/src/main/res/values-ru/strings.xml`
- `app/build.gradle` (версия)

## Проверки

- Символьная целостность: баланс скобок всех изменённых файлов, отсутствие
  дубликатов строковых ресурсов, все `R.string.*` определены (en/ru).
- Согласованность API: все вызывающие стороны `createAndOpenVolume`,
  `importLocalDirectory`, `importFilesFromUris`, `startExplorer`,
  `volumeTask/newTask` обновлены; мёртвых ссылок нет.
- Сценарии, проверенные трассировкой кода: отмена импорта из уведомления;
  ошибка шифрования gocryptfs (-1/-2) и CryFS; занятое имя `X_encrypted`;
  повторное открытие тома после автоблокировки; повторное шифрование той же
  папки; выбор тома через `/sdcard` и `/storage/emulated/0`; выключение экрана
  и уход в фон во время шифрования; поворот экрана во время создания тома.
