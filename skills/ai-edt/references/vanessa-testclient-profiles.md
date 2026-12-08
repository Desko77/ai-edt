# Saved Vanessa TestClient profiles

How to prepare named TestClient profiles in stock Vanessa Automation 1.2.042+ and run one `.feature`
under several of them with `vanessa` `launchConfigurationName` + `testClientProfile`. Verified on a
BSP 3.1 demo infobase with Vanessa single 1.2.042.

## Where a profile lives

Vanessa keeps the profile table `ДанныеКлиентовТестирования` in the manager infobase's
`ХранилищеОбщихНастроек`:

- settings object: `VanessaAutomationUF` (standart delivery) or `VanessaAutomationUF_single` (single);
- key: `vanessabehavior_` (single: `vanessabehavior__single`) + `ДанныеКлиентовТестирования`;
- a run without the main form adds `NoForm_` to the key.

Profiles are stored **per 1C user**. A profile saved under one user is invisible to a manager that
logged in as another. Prepare profiles under the same user and in the same mode that will read them.
The simplest way: prepare them with the very same `vanessa` call (same `launchConfigurationName` and
`testClientProfile`) and a preparation `.feature`.

## Preparation feature

```gherkin
# language: ru
# encoding: utf-8

Функционал: Подготовка сохраненных профилей TestClient

Сценарий: Пересоздать профили
	# профиль $$TestClientProfile$$
	И я выполняю код встроенного языка
		| 'Для Каждого Имя Из СтрРазделить("Профиль1,Профиль2", ",") Цикл' |
		| '	Для Каждого Строка Из Ванесса.ДанныеКлиентовТестирования.НайтиСтроки(Новый Структура("Имя", Имя)) Цикл' |
		| '		Ванесса.ДанныеКлиентовТестирования.Удалить(Строка);' |
		| '	КонецЦикла;' |
		| 'КонецЦикла;' |
	И я копирую текущий профиль TestClient с установкой параметров:
		| 'Имя подключения' | 'Синоним'  | 'Порт'  |
		| 'Профиль1'        | 'Профиль1' | '48140' |
	И я копирую текущий профиль TestClient с установкой параметров:
		| 'Имя подключения' | 'Синоним'  | 'Порт'  |
		| 'Профиль2'        | 'Профиль2' | '48143' |
	И я выполняю код встроенного языка
		| 'Ванесса.СохранитьКлиентовТестирования();' |
```

- The copy step adds a row and inherits the connection string, client type and extra parameters
  from the current profile; list only what changes (name, synonym, port, optionally login/password).
- Copying again under the same name adds a second row, so the feature deletes rows with those names first.
- The copy step does not persist the table, and a batch run does not persist it after connecting
  either. `Ванесса.СохранитьКлиентовТестирования()` does.
- `vanessa` refuses a named-profile feature without the literal `$$TestClientProfile$$`; a comment line is enough.
- The test user's password stays in Vanessa's settings in the infobase. Never put a real password there.

## Run feature

```gherkin
Контекст:
	И в таблице клиентов тестирования я активизирую строку '$$TestClientProfile$$'
	И я подключаю профиль TestClient "$$TestClientProfile$$"

Сценарий: Проверка
	И я закрываю все окна клиентского приложения

Сценарий: Закрыть свой TestClient
	И я закрываю TestClient "$$TestClientProfile$$"
```

- The last scenario closes the connected TestClient. Without it the manager exits, the TestClient
  stays, and the run waits for its deadline (`Pending`, then cancel).
- `vanessa` substitutes the profile name and passes `ShowMainForm`, so Vanessa loads the saved table.
  The answer reports `scenario=passed` only when every scenario finished and passed.
- The launch configuration must store an explicit user; an exactly empty password is accepted for a
  user without one.

## Refusals

| Message | Cause |
|---|---|
| `Не найден профиль клиента тестирования` | Table not loaded: run without the main form, another 1C user, or the profile was never saved |
| `Найдено несколько строк с профилем` | Not exactly one row with that name: a repeated copy without deleting the old row, or **no such profile at all** - the activation step prints this message for zero rows too |
| `Не получилось подключить TestClient.` | The client did not log in: a login window without a user, or sessions of another platform version |
| `Существуют активные сеансы ... другой версии` | The `1cv8.exe` configured for Vanessa differs from the platform version of open sessions, e.g. EDT's |
