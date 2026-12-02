// AI-EDT ephemeral login adapter - manager role form module.
// Copyright (C) 2026 Desko77 (https://github.com/Desko77)
// Licensed under AGPL-3.0-or-later
//
// One ephemeral login run, 1C side. This form is the whole manager role. It reads its
// contract from the /C launch parameters, creates exactly one tested application in memory,
// connects it to the pinned IPv4 loopback endpoint and reports its own state to a run-local
// file. It never writes profile or settings storage, never reads a window title, never takes
// a screenshot and never touches the operator's login window: the operator logs in by hand.
//
// The only platform API it uses is the documented testing API: the tested application
// constructor with an explicit host and port, УстановитьСоединение, ПолучитьПодчиненныеОбъекты,
// РазорватьСоединение and the window's Основное property. A missing window is never read as
// an authentication failure, and a lost connection is re-established to the same pinned
// endpoint only - there is no fallback endpoint and no client relaunch.
//
// One deliberate style deviation: the loopback address is a pinned IPv4 literal by design,
// so the hardcode-network-address diagnostic is accepted for it and documented here.

#Область ОписаниеПеременных

// The parsed launch contract: Маркер, Порт, КлючПрогона, Версия, ФайлСостояния, ФайлОстановки.
Перем КонтрактЭкспорт;

// The one tested application of this run, or Неопределено while (re)connecting.
Перем ПриложениеТеста;

// Connection attempts made to the pinned endpoint since the last success.
Перем ПопытокСоединения;

// The last state reported, so a state is written when it changes.
Перем ПоследнееСостояние;

#КонецОбласти

#Область ОбработчикиСобытийФормы

&НаКлиенте
Процедура ПриОткрытии(Отказ)
	КонтрактЭкспорт = РазобратьКонтрактЗапуска(ПараметрыЗапуска);
	ПриложениеТеста = Неопределено;
	ПопытокСоединения = 0;
	ПоследнееСостояние = "";
	Если КонтрактЭкспорт = Неопределено Тогда
		ЗаписатьСостояние("contractError", "launch parameters are not an EphemeralAttach contract");
		Отказ = Истина;
		ЗавершитьРаботуСистемы(Ложь);
		Возврат;
	КонецЕсли;
	Если НЕ ВерсияСовпадает(КонтрактЭкспорт.Версия) Тогда
		ЗаписатьСостояние("versionMismatch", "adapter version differs from the launch contract");
		Отказ = Истина;
		ЗавершитьРаботуСистемы(Ложь);
		Возврат;
	КонецЕсли;
	ЭтаФорма.Заголовок = "Ephemeral login adapter: " + КонтрактЭкспорт.КлючПрогона;
	ЗаписатьСостояние("starting", "run key " + КонтрактЭкспорт.КлючПрогона);
	// One second per tick: the state machine reconnects, watches windows and reports changes.
	ПодключитьОбработчикОжидания("ШагСостояния", 1, Ложь);
КонецПроцедуры

&НаКлиенте
Процедура ПередЗакрытием(Отказ, Завершение, СтандартнаяОбработка)
	// Closing the form by hand is also a stop request: the state says so and the client exits.
	ОтключитьОбработчикОжидания("ШагСостояния");
	Если ПоследнееСостояние <> "closed" Тогда
		ЗаписатьСостояние("closed", "the manager form was closed");
	КонецЕсли;
	РазорватьСоединениеБезОшибок();
КонецПроцедуры

#КонецОбласти

#Область СлужебныеПроцедурыИФункции

&НаКлиенте
Процедура ШагСостояния()
	Если ФайлСуществует(КонтрактЭкспорт.ФайлОстановки) Тогда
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
			ОстановитьПрогон();
		ИначеЕсли ПоследнееСостояние <> "connecting" Тогда
			ЗаписатьСостояние("connecting", "waiting for the pinned endpoint");
		Иначе
			// Already reported as connecting; a retry needs no new state line.
			ЭтаФорма.Заголовок = "Ephemeral login adapter: connecting";
		КонецЕсли;
	КонецПопытки;
КонецПроцедуры

&НаКлиенте
Процедура ШагНаблюдения()
	Окна = Неопределено;
	Попытка
		Окна = ПриложениеТеста.ПолучитьПодчиненныеОбъекты();
	Исключение
		// The tested application is gone. Reconnect to the same pinned endpoint only;
		// no other endpoint exists in this contract and no client is relaunched here.
		РазорватьСоединениеБезОшибок();
		ПриложениеТеста = Неопределено;
		ПопытокСоединения = 0;
		ЗаписатьСостояние("unknown", "connection to the tested application was lost; reconnecting to the pinned endpoint");
		Возврат;
	КонецПопытки;
	ЕстьГлавноеОкно = Ложь;
	ЕстьОкно = Окна.Количество() > 0;
	Для Каждого Окно Из Окна Цикл
		Если Окно.Основное Тогда
			ЕстьГлавноеОкно = Истина;
			Прервать;
		КонецЕсли;
	КонецЦикла;
	Если ЕстьГлавноеОкно Тогда
		Если ПоследнееСостояние <> "ready" Тогда
			ЗаписатьСостояние("ready", "the main window of the tested application is displayed");
		КонецЕсли;
	ИначеЕсли ЕстьОкно Тогда
		// A non-main window is displayed. Most often that is the login dialog, but the
		// adapter does not look inside it: the operator logs in by hand.
		Если ПоследнееСостояние <> "waitingForLogin" Тогда
			ЗаписатьСостояние("waitingForLogin", "a non-main window is displayed; the operator logs in by hand");
		КонецЕсли;
	Иначе
		// Nothing is displayed. That is not an authentication failure and not readiness.
		Если ПоследнееСостояние <> "unknown" Тогда
			ЗаписатьСостояние("unknown", "no window of the tested application is displayed");
		КонецЕсли;
	КонецЕсли;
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
Процедура ОстановитьПрогон()
	ОтключитьОбработчикОжидания("ШагСостояния");
	ЗаписатьСостояние("closed", "stop file observed");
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
		ЭтаФорма.Заголовок = "Ephemeral login adapter: " + ПоследнееСостояние;
	КонецПопытки;
КонецПроцедуры

&НаКлиенте
Функция ВерсияСовпадает(Знач ЗаявленнаяВерсия)
	Возврат ЗаявленнаяВерсия = ВерсияАдаптера();
КонецФункции

&НаКлиенте
Функция ВерсияАдаптера()
	// Must stay equal to the object module's version: the pair is one adapter.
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
		Если Пара.Количество() <> 2
			ИЛИ НЕ ДобавитьПаруКонтракта(Контракт, СокрЛП(Пара[0]), СокрЛП(Пара[1])) Тогда
			// An unknown or malformed key is not part of the contract: refuse, never ignore.
			Возврат Неопределено;
		КонецЕсли;
	КонецЦикла;
	Если НЕ КонтрактПолон(Контракт) Тогда
		Возврат Неопределено;
	КонецЕсли;
	Возврат Контракт;
КонецФункции

&НаКлиенте
Функция МаркерКонтракта()
	Возврат "EphemeralAttach";
КонецФункции

&НаКлиенте
Функция ДобавитьПаруКонтракта(Контракт, Ключ, Значение)
	Если ПустаяСтрока(Значение) Тогда
		Возврат Ложь;
	КонецЕсли;
	Если Ключ = "Port" Тогда
		Порт = 0;
		Попытка
			Порт = Число(Значение);
		Исключение
			Возврат Ложь;
		КонецПопытки;
		Контракт.Вставить("Порт", Порт);
	ИначеЕсли Ключ = "Key" Тогда
		Контракт.Вставить("КлючПрогона", Значение);
	ИначеЕсли Ключ = "Adapter" Тогда
		Контракт.Вставить("Версия", Значение);
	ИначеЕсли Ключ = "StateFile" Тогда
		Контракт.Вставить("ФайлСостояния", Значение);
	ИначеЕсли Ключ = "StopFile" Тогда
		Контракт.Вставить("ФайлОстановки", Значение);
	Иначе
		Возврат Ложь;
	КонецЕсли;
	Возврат Истина;
КонецФункции

&НаКлиенте
Функция КонтрактПолон(Контракт)
	Возврат Контракт.Свойство("Порт")
		И Контракт.Свойство("КлючПрогона")
		И Контракт.Свойство("Версия")
		И Контракт.Свойство("ФайлСостояния")
		И Контракт.Свойство("ФайлОстановки");
КонецФункции

&НаКлиенте
Процедура ЗаписатьСостояние(Знач Состояние, Знач Пояснение)
	ПоследнееСостояние = Состояние;
	ЭтаФорма.Заголовок = "Ephemeral login adapter: " + Состояние;
	Если КонтрактЭкспорт = Неопределено ИЛИ НЕ КонтрактЭкспорт.Свойство("ФайлСостояния") Тогда
		Возврат;
	КонецЕсли;
	ОтметкаВремени = Формат(ТекущаяДатаСеанса(), "ДФ=yyyyMMddHHmmss");
	СтрокаJSON = "{""ts"":""" + ОтметкаВремени
		+ """,""state"":""" + ЭкранироватьJson(Состояние)
		+ """,""note"":""" + ЭкранироватьJson(Пояснение) + """}";
	Попытка
		Запись = Новый ЗаписьТекста(КонтрактЭкспорт.ФайлСостояния, КодировкаТекста.UTF8, , Истина);
		Запись.ЗаписатьСтроку(СтрокаJSON);
		Запись.Закрыть();
	Исключение
		// The run keeps its own state in the window title; the stop file still ends it.
		ЭтаФорма.Заголовок = "Ephemeral login adapter: " + Состояние + " (state file unavailable)";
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
