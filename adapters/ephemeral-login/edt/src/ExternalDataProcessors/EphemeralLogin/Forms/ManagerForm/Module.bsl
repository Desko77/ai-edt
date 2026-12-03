// AI-EDT ephemeral login adapter - manager role form module.
// Copyright (C) 2026 Desko77 (https://github.com/Desko77)
// Licensed under AGPL-3.0-or-later
//
// One ephemeral login run, 1C side. This form is the whole manager role: the processor has no
// object module, so this module is the single place the adapter version lives. It reads its
// contract from the /C launch parameter (the documented global ПараметрЗапуска), creates
// exactly one tested application in memory, connects it to the pinned IPv4 loopback endpoint
// and reports its own state to a run-local file inside the run directory named by the
// contract. It never writes profile or settings storage, never reads any window's title or
// contents, never takes a screenshot and never touches the operator's login window.
//
// The only platform API it uses is the documented testing API: the tested application
// constructor with an explicit host and port, УстановитьСоединение, ПолучитьПодчиненныеОбъекты,
// РазорватьСоединение and the window's Основное property, plus the main window's ВыполнитьКоманду
// for the one controlled action. Displayed windows are evidence, never verdicts: a main window
// does not prove access, and a non-main window is not identified as a login dialog. The only
// transition to action is the operator pressing the confirm command of this form, and the
// confirmation is taken only on a main window observed at that very moment. The action is
// dispatched once per run, in the same handler, on that same window - never by a later tick,
// never again after a lost connection or a refused command.
//
// One deliberate style deviation: the loopback address is a pinned IPv4 literal by design, so
// the hardcode-network-address diagnostic is accepted for it and documented here.

#Область ОписаниеПеременных

// The parsed launch contract: Порт, КлючПрогона, Версия, КаталогПрогона, Действие (optional).
// The module variables carry an explicit &НаКлиенте: this is a managed form module, and the whole
// manager role is client code.
&НаКлиенте
Перем КонтрактЭкспорт;

// The one tested application of this run, or Неопределено while (re)connecting.
&НаКлиенте
Перем ПриложениеТеста;

// Connection attempts made to the pinned endpoint since the last success.
&НаКлиенте
Перем ПопытокСоединения;

// The last state reported, so a state is written when it changes.
&НаКлиенте
Перем ПоследнееСостояние;

// The operator confirmed on the current connection. It is evidence for the state report only:
// no tick acts on it, and a lost connection forgets it.
&НаКлиенте
Перем ОператорПодтвердил;

// The one controlled action was dispatched (or refused) in this run. It never runs twice,
// whatever happens to the connection afterwards.
&НаКлиенте
Перем ДействиеВыполнено;

// The run is being ended by its own code after the terminal reason was written: by the
// stop file, by the connection attempts running out, or by a refused opening. The form
// close that follows is not the operator's and must not replace that reason.
&НаКлиенте
Перем ПрогонЗавершается;

#КонецОбласти

#Область ОбработчикиСобытийФормы

&НаКлиенте
Процедура ПриОткрытии(Отказ)
	КонтрактЭкспорт = РазобратьКонтрактЗапуска(ПараметрЗапуска);
	ПриложениеТеста = Неопределено;
	ПопытокСоединения = 0;
	ПоследнееСостояние = "";
	ОператорПодтвердил = Ложь;
	ДействиеВыполнено = Ложь;
	ПрогонЗавершается = Ложь;
	// A refused opening records its reason and ends the run. The flag says that the close
	// which follows is this ending, so nothing relabels the recorded reason as a plain close.
	Если КонтрактЭкспорт = Неопределено Тогда
		ЗаписатьСостояние("contractError", "launch parameters are not an EphemeralAttach contract");
		Отказ = Истина;
		ПрогонЗавершается = Истина;
		ЗавершитьРаботуСистемы(Ложь);
		Возврат;
	КонецЕсли;
	Если НЕ ВерсияСовпадает(КонтрактЭкспорт.Версия) Тогда
		ЗаписатьСостояние("versionMismatch", "adapter version differs from the launch contract");
		Отказ = Истина;
		ПрогонЗавершается = Истина;
		ЗавершитьРаботуСистемы(Ложь);
		Возврат;
	КонецЕсли;
	Заголовок = ЗаголовокПрогона();
	ЗаписатьСостояние("starting", "run key " + КонтрактЭкспорт.КлючПрогона);
	// One second per tick: the state machine reconnects, watches windows and reports changes.
	ПодключитьОбработчикОжидания("ШагСостояния", 1, Ложь);
КонецПроцедуры

&НаКлиенте
Процедура ПередЗакрытием(Отказ, ЗавершениеРаботы, ТекстПредупреждения, СтандартнаяОбработка)
	// Closing the form by hand is a stop request, recorded as evidence, and the tested
	// application is disconnected. Whether the manager process then exits is not claimed
	// here: that is the owned containment's guarantee on the Java side, not this form's.
	ОтключитьОбработчикОжидания("ШагСостояния");
	// A close that follows the run's own ending is not the operator's: its terminal reason
	// is already written, and no line replaces it. Any other close is the operator's.
	Если НЕ ПрогонЗавершается Тогда
		ЗаписатьСостояние("closed", "the manager form was closed");
	КонецЕсли;
	РазорватьСоединениеБезОшибок();
КонецПроцедуры

#КонецОбласти

#Область ОбработчикиКомандФормы

&НаКлиенте
Процедура ПодтвердитьГотовность(Команда)
	// The confirmation is taken only on a main window displayed at the very moment of the
	// click, observed by this handler itself. Consent is never stored for a later tick, and a
	// window that appears later never inherits it: a confirmation pressed while a login window
	// or nothing is displayed is refused, and the operator confirms again once the main window
	// is there. The one action is dispatched here, on that same window, and nowhere else.
	Если ПриложениеТеста = Неопределено Тогда
		ЗаписатьСостояние("confirmRefused", "no tested application is connected; nothing to confirm");
		Возврат;
	КонецЕсли;
	Окна = НаблюдатьОкна();
	Если Окна = Неопределено Тогда
		ЗаписатьСостояние("confirmRefused", "the tested application did not answer; nothing was confirmed");
		Возврат;
	КонецЕсли;
	ГлавноеОкно = НайтиГлавноеОкно(Окна);
	Если ГлавноеОкно = Неопределено Тогда
		ЗаписатьСостояние("confirmRefused",
			"no main window of the tested application is displayed now; confirm again when it is");
		Возврат;
	КонецЕсли;
	ОператорПодтвердил = Истина;
	ЗаписатьСостояние("operatorConfirmed", "the operator confirmed on the main window displayed now");
	ШагДействия(ГлавноеОкно);
КонецПроцедуры

#КонецОбласти

#Область СлужебныеПроцедурыИФункции

&НаКлиенте
Процедура ШагСостояния()
	Если ФайлСуществуетЛокально(ФайлОстановки()) Тогда
		ОстановитьПрогон();
		Возврат;
	КонецЕсли;
	Если ПриложениеТеста = Неопределено Тогда
		ШагПодключения();
		Возврат;
	КонецЕсли;
	ШагНаблюдения();
КонецПроцедуры

&НаКлиенте
Процедура ШагПодключения()
	Попытка
		ПриложениеТеста = ПодключитьсяКЗакрепленнойТочке(КонтрактЭкспорт.Порт);
		ПопытокСоединения = 0;
		ЗаписатьСостояние("connected", "pinned endpoint " + АдресЛокальнойПетли() + ":" + КонтрактЭкспорт.Порт);
	Исключение
		ПопытокСоединения = ПопытокСоединения + 1;
		Если ПопытокСоединения >= ПределПопытокСоединения() Тогда
			ЗаписатьСостояние("transportFailure", "connecting to the pinned endpoint kept failing");
			ЗавершитьПрогон();
		ИначеЕсли ПоследнееСостояние <> "connecting" Тогда
			ЗаписатьСостояние("connecting", "waiting for the pinned endpoint");
		Иначе
			Заголовок = ЗаголовокПрогона() + ": connecting";
		КонецЕсли;
	КонецПопытки;
КонецПроцедуры

&НаКлиенте
Функция НаблюдатьОкна()
	// One observation of the tested application's windows, or Неопределено when it did not
	// answer. A lost connection is handled here once, for the tick and the confirm command
	// alike: the reference is dropped, the connection-level confirmation is forgotten and the
	// run reconnects to the same pinned endpoint. The one action is NOT replayed after that:
	// ДействиеВыполнено survives the reconnect.
	Попытка
		Возврат ПриложениеТеста.ПолучитьПодчиненныеОбъекты();
	Исключение
		РазорватьСоединениеБезОшибок();
		ПопытокСоединения = 0;
		ОператорПодтвердил = Ложь;
		Возврат Неопределено;
	КонецПопытки;
КонецФункции

&НаКлиенте
Процедура ШагНаблюдения()
	Окна = НаблюдатьОкна();
	Если Окна = Неопределено Тогда
		ЗаписатьСостояние("unknown", "connection to the tested application was lost; reconnecting to the pinned endpoint");
		Возврат;
	КонецЕсли;
	ГлавноеОкно = НайтиГлавноеОкно(Окна);
	Если ГлавноеОкно = Неопределено Тогда
		ЗаписатьСостояниеБезГлавногоОкна(Окна);
		Возврат;
	КонецЕсли;
	// The main window is displayed. That is display evidence only: it does not prove the
	// client is authenticated or ready to act, and this tick never acts on it. Only the
	// operator's confirmation does, and the confirm command takes it on its own observation.
	Если ПоследнееСостояние <> "mainWindowShown" И НЕ ОператорПодтвердил Тогда
		ЗаписатьСостояние("mainWindowShown", "the main window of the tested application is displayed");
	КонецЕсли;
КонецПроцедуры

&НаКлиенте
Функция НайтиГлавноеОкно(Окна)
	// The loop variable is not named "Окно": in a managed form module that name is the read-only
	// property of the form itself, and a loop variable is written to.
	Для Каждого ОкноПриложения Из Окна Цикл
		Если ОкноПриложения.Основное Тогда
			Возврат ОкноПриложения;
		КонецЕсли;
	КонецЦикла;
	Возврат Неопределено;
КонецФункции

&НаКлиенте
Процедура ЗаписатьСостояниеБезГлавногоОкна(Окна)
	// A non-main window or none. What is displayed is not identified here: it is not
	// read as a login dialog, and an empty display is not an authentication failure.
	Если Окна.Количество() > 0 Тогда
		Если ПоследнееСостояние <> "blocked" Тогда
			ЗаписатьСостояние("blocked", "a non-main window is displayed and is not identified");
		КонецЕсли;
	Иначе
		Если ПоследнееСостояние <> "unknown" Тогда
			ЗаписатьСостояние("unknown", "no window of the tested application is displayed");
		КонецЕсли;
	КонецЕсли;
КонецПроцедуры

&НаКлиенте
Процедура ШагДействия(ГлавноеОкно)
	// Called only by the confirm command, on the main window it observed at the moment of the
	// click. Never by the state tick, never on a window found later.
	Если ДействиеВыполнено Тогда
		ЗаписатьСостояние("replayRefused",
			"the one controlled action of this run was already dispatched; nothing is replayed");
		Возврат;
	КонецЕсли;
	Если НЕ КонтрактЭкспорт.Свойство("Действие") Тогда
		ЗаписатьСостояние("operatorConfirmed", "no controlled action was requested; waiting for the stop file");
		Возврат;
	КонецЕсли;
	// The flag goes up before the dispatch: whatever the client answers, this run dispatches
	// once. A refused command is not retried, and a reconnect never leads here again.
	ДействиеВыполнено = Истина;
	Попытка
		ГлавноеОкно.ВыполнитьКоманду(НавигационнаяСсылкаСписка(КонтрактЭкспорт.Действие));
		// The honest endpoint of this adapter: the navigation command was accepted by the
		// tested client. Which form the client then displays is not attested here - the testing
		// API offers only a wait on any tested form, which proves nothing about the requested
		// list - so no state claims the list opened. The live check confirms the list
		// independently. No scenario, no step library, no window content is read back.
		ЗаписатьСостояние("actionDispatched",
			"one list-navigation command was accepted by the tested client; "
			+ "the displayed form is not verified here");
	Исключение
		ЗаписатьСостояние("actionFailed",
			"the navigation command was refused by the tested client; it is not replayed in this run");
	КонецПопытки;
КонецПроцедуры

&НаКлиенте
Функция ПодключитьсяКЗакрепленнойТочке(Знач Порт)
	// The endpoint is pinned: the IPv4 loopback literal and the port from the contract.
	// There is no name resolution, no alternate endpoint and no fallback.
	Приложение = Новый ТестируемоеПриложение(АдресЛокальнойПетли(), Порт);
	Приложение.УстановитьСоединение();
	Возврат Приложение;
КонецФункции

&НаКлиенте
Функция АдресЛокальнойПетли()
	// Deliberately the IPv4 literal: the contract forbids name resolution, so the address
	// cannot come from configuration and cannot be resolved to something else.
	Возврат "127.0.0.1";
КонецФункции

&НаКлиенте
Функция ПределПопытокСоединения()
	// Two minutes of one-second retries, then the run reports a transport failure.
	Возврат 120;
КонецФункции

&НаКлиенте
Функция ЗаголовокПрогона()
	Возврат "Ephemeral login adapter: " + КонтрактЭкспорт.КлючПрогона;
КонецФункции

&НаКлиенте
Функция ФайлСостояния()
	Возврат КонтрактЭкспорт.КаталогПрогона + "\" + "ai-edt-ephemeral-state.json";
КонецФункции

&НаКлиенте
Функция ФайлОстановки()
	Возврат КонтрактЭкспорт.КаталогПрогона + "\" + "ai-edt-ephemeral-stop.flag";
КонецФункции

&НаКлиенте
Функция ФайлСуществуетЛокально(Знач Путь)
	// The documented object check; the global ФайлСуществует is not in the platform help.
	// Two statements: the EDT parser does not accept a member access chained on a New expression.
	ПроверкаФайла = Новый Файл(Путь);
	Возврат ПроверкаФайла.Существует();
КонецФункции

&НаКлиенте
Процедура ОстановитьПрогон()
	// The stop file was observed: the run's graceful stop. Its reason is recorded here, by
	// the code that observed it, and nowhere else may claim it.
	ЗаписатьСостояние("closed", "stop file observed");
	ЗавершитьПрогон();
КонецПроцедуры

&НаКлиенте
Процедура ЗавершитьПрогон()
	// Ends the run after its terminal reason was written, whichever code observed it: the
	// stop file, or the connection attempts running out. Nothing is recorded here - a
	// generic line would replace that reason or claim a stop file that was not seen.
	ПрогонЗавершается = Истина;
	ОтключитьОбработчикОжидания("ШагСостояния");
	РазорватьСоединениеБезОшибок();
	ЗавершитьРаботуСистемы(Ложь);
КонецПроцедуры

&НаКлиенте
Процедура РазорватьСоединениеБезОшибок()
	Если ПриложениеТеста = Неопределено Тогда
		Возврат;
	КонецЕсли;
	ПриложениеРазрыва = ПриложениеТеста;
	ПриложениеТеста = Неопределено;
	Попытка
		ПриложениеРазрыва.РазорватьСоединение();
	Исключение
		// The tested application is usually already gone; the reference stays dropped and
		// the window title keeps showing the run's last state.
		Заголовок = ЗаголовокПрогона() + ": " + ПоследнееСостояние;
	КонецПопытки;
КонецПроцедуры

&НаКлиенте
Функция ВерсияСовпадает(Знач ЗаявленнаяВерсия)
	Возврат ЗаявленнаяВерсия = ВерсияАдаптера();
КонецФункции

&НаКлиенте
Функция ВерсияАдаптера()
	// The single source of the adapter version: this processor has no object module, so the
	// version lives here and nowhere else. The launch contract must name exactly it.
	Возврат "13.ephemeral.1";
КонецФункции

&НаКлиенте
Функция РазобратьКонтрактЗапуска(Знач СтрокаПараметров)
	Если ПустаяСтрока(СтрокаПараметров) Тогда
		Возврат Неопределено;
	КонецЕсли;
	Части = СтрРазделить(СтрокаПараметров, ";", Ложь);
	Если Части.Количество() = 0 ИЛИ СокрЛП(Части[0]) <> МаркерКонтракта() Тогда
		Возврат Неопределено;
	КонецЕсли;
	Контракт = Новый Структура;
	Для Индекс = 1 По Части.Количество() - 1 Цикл
		Пара = СтрРазделить(Части[Индекс], "=", Ложь);
		Если Пара.Количество() <> 2 Тогда
			Возврат Неопределено;
		КонецЕсли;
		Ключ = СокрЛП(Пара[0]);
		// A key appearing twice is ambiguous, not a chance to overwrite: refuse it.
		Если Контракт.Свойство(КлючКонтракта(Ключ)) Тогда
			Возврат Неопределено;
		КонецЕсли;
		Если НЕ ДобавитьПаруКонтракта(Контракт, Ключ, Пара[1]) Тогда
			// An unknown or malformed key is not part of the contract: refuse, never ignore.
			Возврат Неопределено;
		КонецЕсли;
	КонецЦикла;
	Если НЕ КонтрактПолон(Контракт) ИЛИ НЕ КаталогПрогонаГоден(Контракт.КаталогПрогона) Тогда
		Возврат Неопределено;
	КонецЕсли;
	Возврат Контракт;
КонецФункции

&НаКлиенте
Функция КлючКонтракта(Знач Ключ)
	// The contract-internal name of a key, for the duplicate check. An unknown key maps to
	// its own spelling, so the insert below refuses it rather than colliding.
	Если Ключ = "Port" Тогда
		Возврат "Порт";
	КонецЕсли;
	Если Ключ = "Key" Тогда
		Возврат "КлючПрогона";
	КонецЕсли;
	Если Ключ = "Adapter" Тогда
		Возврат "Версия";
	КонецЕсли;
	Если Ключ = "RunDir" Тогда
		Возврат "КаталогПрогона";
	КонецЕсли;
	Если Ключ = "Action" Тогда
		Возврат "Действие";
	КонецЕсли;
	Возврат Ключ;
КонецФункции

&НаКлиенте
Функция МаркерКонтракта()
	Возврат "EphemeralAttach";
КонецФункции

&НаКлиенте
Функция ДобавитьПаруКонтракта(Контракт, Ключ, Значение)
	Если Ключ = "Port" Тогда
		Возврат ДобавитьПортКонтракта(Контракт, Значение);
	КонецЕсли;
	Если Ключ = "RunDir" Тогда
		Контракт.Вставить("КаталогПрогона", Значение);
		Возврат Истина;
	КонецЕсли;
	Если Ключ = "Action" Тогда
		Если НЕ ДействиеДопустимо(Значение) Тогда
			Возврат Ложь;
		КонецЕсли;
		Контракт.Вставить("Действие", Значение);
		Возврат Истина;
	КонецЕсли;
	Возврат ДобавитьСтроковыйКлючКонтракта(Контракт, Ключ, Значение);
КонецФункции

&НаКлиенте
Функция ДобавитьПортКонтракта(Контракт, Значение)
	// Digits only, then the number: no exception is used as a type conversion here. The
	// port is a TCP port with its real ceiling, not an unbounded integer.
	Если ПустаяСтрока(Значение) ИЛИ НЕ СтрокаТолькоЦифры(Значение) Тогда
		Возврат Ложь;
	КонецЕсли;
	Порт = Число(Значение);
	Если Порт < 1 ИЛИ Порт > 65535 Тогда
		Возврат Ложь;
	КонецЕсли;
	Контракт.Вставить("Порт", Порт);
	Возврат Истина;
КонецФункции

&НаКлиенте
Функция ДобавитьСтроковыйКлючКонтракта(Контракт, Ключ, Значение)
	Если Ключ = "Key" Тогда
		ИмяКонтракта = "КлючПрогона";
	ИначеЕсли Ключ = "Adapter" Тогда
		ИмяКонтракта = "Версия";
	Иначе
		// No other key exists in the contract; a value is never a free path.
		Возврат Ложь;
	КонецЕсли;
	Если ПустаяСтрока(Значение) Тогда
		Возврат Ложь;
	КонецЕсли;
	Контракт.Вставить(ИмяКонтракта, Значение);
	Возврат Истина;
КонецФункции

&НаКлиенте
Функция СтрокаТолькоЦифры(Знач Строка)
	Для Позиция = 1 По СтрДлина(Строка) Цикл
		Символ = Сред(Строка, Позиция, 1);
		Если СтрНайти("0123456789", Символ) = 0 Тогда
			Возврат Ложь;
		КонецЕсли;
	КонецЦикла;
	Возврат Истина;
КонецФункции

&НаКлиенте
Функция КонтрактПолон(Контракт)
	Возврат Контракт.Свойство("Порт")
		И Контракт.Свойство("КлючПрогона")
		И Контракт.Свойство("Версия")
		И Контракт.Свойство("КаталогПрогона");
КонецФункции

&НаКлиенте
Функция КаталогПрогонаГоден(Знач Каталог)
	// The run directory is the only place this run writes to. The launcher mints it; this side
	// can only check its fixed shape and does: it must exist as a directory, and the state and
	// stop file names are derived from it - the contract carries no file paths at all. A full
	// absolute path is required, without parent-relative segments: a relative spelling could
	// resolve somewhere else. Constant file names alone do not make a directory run-local; the
	// minting side does.
	Если ПустаяСтрока(Каталог) Тогда
		Возврат Ложь;
	КонецЕсли;
	Если СтрНайти(Каталог, "..") > 0 Тогда
		Возврат Ложь;
	КонецЕсли;
	Если НЕ ЭтоАбсолютныйПуть(Каталог) Тогда
		Возврат Ложь;
	КонецЕсли;
	ПроверкаКаталога = Новый Файл(Каталог);
	Возврат ПроверкаКаталога.Существует() И ПроверкаКаталога.ЭтоКаталог();
КонецФункции

&НаКлиенте
Функция ЭтоАбсолютныйПуть(Знач Путь)
	// Windows drive letter, UNC or POSIX root - anything that cannot re-anchor when the
	// current directory changes. A relative spelling is refused.
	Если СтрДлина(Путь) < 3 Тогда
		Возврат Ложь;
	КонецЕсли;
	Первая = Сред(Путь, 1, 1);
	Вторая = Сред(Путь, 2, 1);
	Третья = Сред(Путь, 3, 1);
	Буква = (Первая >= "A" И Первая <= "Z") ИЛИ (Первая >= "a" И Первая <= "z");
	Если Буква И Вторая = ":" И (Третья = "\" ИЛИ Третья = "/") Тогда
		Возврат Истина;
	КонецЕсли;
	Если Лев(Путь, 2) = "\\" ИЛИ Лев(Путь, 2) = "//" Тогда
		Возврат Истина;
	КонецЕсли;
	Если Первая = "\" ИЛИ Первая = "/" Тогда
		Возврат Истина;
	КонецЕсли;
	Возврат Ложь;
КонецФункции

&НаКлиенте
Функция ДействиеДопустимо(Знач Действие)
	// The only action kind is one list-form navigation. The object name is a dot-separated
	// metadata name with no separators, quotes or slashes in it.
	ЧастиДействия = СтрРазделить(Действие, ":", Ложь);
	Если ЧастиДействия.Количество() <> 2 ИЛИ ЧастиДействия[0] <> "OpenList" Тогда
		Возврат Ложь;
	КонецЕсли;
	ИмяОбъекта = ЧастиДействия[1];
	Если ПустаяСтрока(ИмяОбъекта) ИЛИ СтрДлина(ИмяОбъекта) > 200 Тогда
		Возврат Ложь;
	КонецЕсли;
	Для Каждого Запрещенный Из ЗапрещенныеВИмениОбъекта() Цикл
		Если СтрНайти(ИмяОбъекта, Запрещенный) > 0 Тогда
			Возврат Ложь;
		КонецЕсли;
	КонецЦикла;
	ЧастиИмени = СтрРазделить(ИмяОбъекта, ".", Ложь);
	Возврат ЧастиИмени.Количество() >= 2;
КонецФункции

&НаКлиенте
Функция ЗапрещенныеВИмениОбъекта()
	Запрещенные = Новый Массив;
	Запрещенные.Добавить(" ");
	Запрещенные.Добавить("""");
	Запрещенные.Добавить("\");
	Запрещенные.Добавить("/");
	Запрещенные.Добавить(";");
	Запрещенные.Добавить("=");
	Запрещенные.Добавить(":");
	Запрещенные.Добавить("%");
	Запрещенные.Добавить("<");
	Запрещенные.Добавить(">");
	Возврат Запрещенные;
КонецФункции

&НаКлиенте
Функция НавигационнаяСсылкаСписка(Знач Действие)
	Возврат "e1cib/list/" + СтрРазделить(Действие, ":", Ложь)[1];
КонецФункции

&НаКлиенте
Процедура ЗаписатьСостояние(Знач Состояние, Знач Пояснение)
	ПоследнееСостояние = Состояние;
	// The contract is checked before anything reads it. The contractError report is made
	// while КонтрактЭкспорт is still Неопределено, and that refusal must not fail on its
	// own title. The check stands alone in its own Если: it does not rely on the order in
	// which ИЛИ evaluates its operands.
	Если КонтрактЭкспорт = Неопределено Тогда
		// There is no run key to name and no trusted location to write to: the title names
		// the state alone, and nothing is written.
		Заголовок = "Ephemeral login adapter: " + Состояние;
		Возврат;
	КонецЕсли;
	Заголовок = ЗаголовокПрогона() + ": " + Состояние;
	Если НЕ КонтрактЭкспорт.Свойство("КаталогПрогона") Тогда
		// A contract without the run directory has no trusted place to write to either.
		Возврат;
	КонецЕсли;
	// Every line carries the run key and the version this module actually holds, so a state
	// file is evidence of THIS run only and never trusted by its content alone. The stamp is
	// the client computer's clock: the session date is a server call that a thin client
	// cannot make, and this manager may be a thin client.
	ОтметкаВремени = Формат(ТекущаяДата(), "ДФ=yyyyMMddHHmmss");
	СтрокаJSON = "{""ts"":""" + ОтметкаВремени
		+ """,""runKey"":""" + ЭкранироватьJson(КонтрактЭкспорт.КлючПрогона)
		+ """,""adapter"":""" + ЭкранироватьJson(ВерсияАдаптера())
		+ """,""state"":""" + ЭкранироватьJson(Состояние)
		+ """,""note"":""" + ЭкранироватьJson(Пояснение) + """}";
	Попытка
		Запись = Новый ЗаписьТекста(ФайлСостояния(), КодировкаТекста.UTF8, , Истина);
		Запись.ЗаписатьСтроку(СтрокаJSON);
		Запись.Закрыть();
	Исключение
		Заголовок = ЗаголовокПрогона() + ": " + Состояние + " (state file unavailable)";
	КонецПопытки;
КонецПроцедуры

&НаКлиенте
Функция ЭкранироватьJson(Знач Значение)
	Значение = СтрЗаменить(Значение, "\", "\\");
	Значение = СтрЗаменить(Значение, """", "\""");
	Значение = СтрЗаменить(Значение, Символы.ПС, "\n");
	Значение = СтрЗаменить(Значение, Символы.ВК, "\r");
	Возврат Значение;
КонецФункции

#КонецОбласти
