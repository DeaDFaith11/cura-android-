# Cura Mobile (Android)

Нативный Android-слайсер, который использует настоящее ядро **CuraEngine** через JNI.
Это не перенос десктопного GUI Cura, а мобильное приложение поверх его слайсера.

## Что работает в MVP

* выбор STL-файла через системный файловый менеджер;
* 3D-превью модели (с вращением пальцем);
* базовые параметры: высота слоя, заполнение, стенки, температуры, скорость;
* слайсинг ядром CuraEngine в фоновом потоке;
* статистика G-code (размер, число слоёв, примерное время из `;TIME:`);
* 2D-превью выбранного слоя с ползунком;
* сохранение G-code в `Загрузки` через MediaStore;
* импорт профилей Cura с ПК: JSON и настоящие `.curaprofile` (ZIP с INI-секциями);
  экспорт текущего профиля обратно в JSON;
* все настройки (параметры печати, эксперт-поля, принтер, язык) сохраняются сразу
  при изменении и переживают перезапуск и смену языка;
* запоминание последнего использованного профиля между запусками;
* поворот модели только после нажатия кнопки «Поворот модели» (иначе экран листается);
* индикатор выполнения слайсинга (этап + процент) от самого CuraEngine;
* режим эксперта с ~20 дополнительными параметрами слайсинга;
* интерфейс на русском и английском, переключатель `RU / EN`;
* подключение к **OctoPrint** и **Klipper (Moonraker)**: проверка связи, загрузка
  G-code, запуск печати и запрос статуса.

## Почему CuraEngine 4.13.2, а не последняя версия

Актуальная CuraEngine (5.9 / 2026) собирается через Conan и тянет protobuf, gRPC,
Arcus, TBB, scripta, cura-formulae-engine и др. Кросс-компиляция всего этого под
Android NDK — отдельный большой проект. Версия **4.13.2** имеет минимальный набор
зависимостей (RapidJSON, stb, bundled Clipper), при этом это то же самое ядро слайсинга
и те же definition-файлы Cura 4.13.2 (`fdmprinter.def.json`, `fdmextruder.def.json`).

Переход на современную ветку — следующий этап (см. ниже).

## Структура

```
app/src/main/cpp/         JNI-мост + CMake, собирающий CuraEngine в .so
app/src/main/java/...     Kotlin UI, ProfileManager, PrinterClient, превью STL/слоёв
app/src/main/assets/definitions/  definition-файлы Cura 4.13.2
app/src/main/res/values*/strings.xml  локализация RU/EN
vendor/curaengine-4.13.2/ исходники ядра (AGPLv3, с JNI-хуками прогресса в
                          CommandLine.cpp и Progress.cpp)
vendor/deps/rapidjson/    заголовки RapidJSON (MIT)
vendor/deps/stb/          заголовки stb (public domain)
tools/                    генератор исходников, тестовый STL, mock-сервер принтера
```

## Сборка

Нужны Android Studio, SDK Platform 36, CMake 3.22.1 и NDK 28 (устанавливаются
автоматически через SDK Manager).

```powershell
$env:JAVA_HOME='C:\Program Files\Android\Android Studio\jbr'
$env:ANDROID_HOME="$env:LOCALAPPDATA\Android\Sdk"
.\gradlew.bat assembleDebug
```

APK: `app/build/outputs/apk/debug/app-debug.apk`

## Установка на планшет по Wi-Fi

```powershell
adb connect 192.168.1.63:42117
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

Для smoke-теста без GUI можно передать путь к STL:

```powershell
adb shell run-as com.example.curaandroid mkdir -p files
adb push cube.stl /data/local/tmp/cube.stl
adb shell run-as com.example.curaandroid cp /data/local/tmp/cube.stl files/cube.stl
adb shell am start -n com.example.curaandroid/.MainActivity `
  --es stl_path /data/user/0/com.example.curaandroid/files/cube.stl
```

Сгенерировать тестовый куб: `python tools\make_test_stl.py cube.stl`.

### Debug-экстра для adb

```powershell
adb shell am start -n com.example.curaandroid/.MainActivity `
  --es stl_path /data/user/0/com.example.curaandroid/files/cube.stl `
  --es profile_path /data/user/0/com.example.curaandroid/files/myprofile.json `
  --es printer_url http://192.168.1.54:18080 `
  --es api_key TESTKEY --ez auto_print true
```

## Профили

Импортируется любой JSON в формате Cura: корневой объект `{"name": "...", "settings": {...}}`
(или `overrides`), либо плоский объект со значениями настроек. Значения могут быть
строками, числами, булевыми или объектами `{"value": ...}`. Если в профиле есть ключ
`layer_height`, `infill_sparse_density` и т.п., он подставляется в поля UI; остальные
параметры уходят в CuraEngine как `-s key=value` поверх встроенных значений.

Кнопка «Экспорт текущего профиля» сохраняет `cura-mobile-profile.json` в Загрузки —
этот файл можно забрать на ПК или отправить другому пользователю.

## Принтеры

| Режим | Проверка | Загрузка | Запуск | Статус |
|---|---|---|---|---|
| OctoPrint | `GET /api/version` | `POST /api/files/local` (multipart, `select=true`) | `POST /api/printer/command` `{"command":"start"}` | `GET /api/job` |
| Klipper / Moonraker | `GET /server/info` | `POST /server/files/upload` (`root=gcodes`) | `POST /printer/print/start` `{"filename":...}` | `GET /printer/objects/query?print_stats&virtual_sdcard` |

Заголовок `X-Api-Key` отправляется, если поле ключа заполнено. В манифесте включён
`usesCleartextTraffic`, поэтому работают обычные `http://` адреса в локальной сети.
Для проверки без реального принтера есть `python tools\mock_printer.py` (порт 18080).

## Ограничения текущей версии

* Некорректные числовые значения (например, температура сопла `0`) отклоняются
  до вызова ядра — иначе `assert()` внутри CuraEngine завершал процесс приложения.
* `Application::run()` в CuraEngine использует singleton и `exit(1)` при ошибках —
  при повторном слайсинге в том же процессе возможны остаточные состояния. Для
  надёжной работы нужно вызывать ядро в отдельном процессе или переписать вход
  через `FffProcessor` напрямую.
* Нет OpenMP: слайсинг идёт в один поток (на тестовом кубе 20×20×10 мм — около 1,3 с).
* Нет 3MF и нескольких экструдеров; профили поддерживаются в упрощённом виде
  (плоский `settings`-JSON, без наследования `inherits_from`).
* Нет авторизации по пользователю/паролю и HTTPS с самоподписанными сертификатами;
  только API-ключ и обычный HTTP.
* Нет USB-OTG отправки — только сетевые OctoPrint / Moonraker.
* Сетевые запросы идут из UI-потока в фоновом `Thread`, но без отмены при повороте экрана.

## Что дальше

1. Перейти на CuraEngine 5.9+ (Conan profile для Android arm64) либо аккуратно
   бэкпортировать нужные функции в 4.13.2.
2. Вынести слайсинг в отдельный процесс/сервис и добавить корректный прогресс.
3. Добавить 3MF и полноценные профили Cura с наследованием.
4. Добавить HTTPS/базовую авторизацию и USB-OTG отправку.

## Лицензии

* CuraEngine — **AGPLv3** (`vendor/curaengine-4.13.2/LICENSE`). При распространении
  приложения исходники должны быть доступны под AGPLv3.
* RapidJSON — MIT, stb — public domain, Clipper — Boost Software License.
