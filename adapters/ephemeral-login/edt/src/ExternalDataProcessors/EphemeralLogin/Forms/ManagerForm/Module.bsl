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
// ОжидатьОтображенияОбъекта, РазорватьСоединение and the window's Основное property, plus the
// main window's ВыполнитьКоманду for the one controlled action. Displayed windows are
// evidence, never verdicts: a main window does not prove access, and a non-main window is
// not identified as a login dialog. The only transition to action is the operator pressing
// the confirm command of this form.
//
// One deliberate style deviation: the loopback address is a pinned IPv4 literal by design, so
// the hardcode-network-address diagnostic is accepted for it and documented here.

#Область ОписаниеПеременных

// The parsed launch contract: Порт, КлючПрогона, Версия, КаталогПрогона, Действие (optional).
Перем КонтрактЭкспорт;

// The one tested application of this run, or Неопределено while (re)connecting.
Перем ПриложениеТеста;

// Connection attempts made to the pinned endpoint since the last success.
Перем ПопытокСоединения;

// The last state reported, so a state is written when it changes.
Перем ПоследнееСостояние;

// The operator confirmed the tested client is ready to act.
Перем ОператорПодтвердил;

// The one controlled action has run; it never runs twice in a run.
Перем ДействиеВыполнено;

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
	ЭтаФорма.Заголовок = ЗаголовокПрогона();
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

&НаКлиенте
Процедура ПодтвердитьГотовность(Команда)
	Если ПриложениеТеста = Неопределено Тогда
		ЗаписатьСостояние(ПоследнееСостояние, "no tested application is connected yet; nothing to confirm");
		Возврат;
	КонецЕсли;
	ОператорПодтвердил = Истина;
	ЗаписатьСостояние("operatorConfirmed", "the operator confirmed the tested client is ready to act");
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
			ОстановитьПрогон();
		ИначеЕсли ПоследнееСостояние <> "connecting" Тогда
			ЗаписатьСостояние("connecting", "waiting for the pinned endpoint");
		Иначе
			ЭтаФорма.Заголовок = ЗаголовокПрогона() + ": connecting";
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
		ПопытокСоединения = 0;
		ОператорПодтвердил = Ложь;
		ЗаписатьСостояние("unknown", "connection to the tested application was lost; reconnecting to the pinned endpoint");
		Возврат;
	КонецПопытки;
	ГлавноеОкно = НайтиГлавноеОкно(Окна);
	Если ГлавноеОкно = Неопределено Тогда
		ЗаписатьСостояниеБезГлавногоОкна(Окна);
		Возврат;
	КонецЕсли;
	// The main window is displayed. That is display evidence only: it does not prove the
	// client is authenticated or ready to act, and nothing acts on it alone.
	Если ПоследнееСостояние <> "mainWindowShown" И НЕ ОператорПодтвердил Тогда
		ЗаписатьСостояние("mainWindowShown", "the main window of the tested application is displayed");
	КонецЕсли;
	Если ОператорПодтвердил Тогда
		ШагДействия(ГлавноеОкно);
	КонецЕсли;
КонецПроцедуры

&НаКлиенте
Функция НайтиГлавноеОкно(Окна)
	Для Каждого Окно Из Окна Цикл
		Если Окно.Основное Тогда
			Возврат Окно;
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
	Если ДействиеВыполнено Тогда
		Возврат;
	КонецЕсли;
	Если НЕ КонтрактЭкспорт.Свойство("Действие") Тогда
		Если ПоследнееСостояние <> "operatorConfirmed" Тогда
			ЗаписатьСостояние("operatorConfirmed", "no controlled action was requested; waiting for the stop file");
		КонецЕсли;
		Возврат;
	КонецЕсли;
	ДействиеВыполнено = Истина;
	// Exactly one controlled action per run, only after the operator confirmed it: open one
	// list form in the tested client through the documented navigation command. No scenario,
	// no step library, no window content is read back.
	Попытка
		ГлавноеОкно.ВыполнитьКоманду(НавигационнаяСсылкаСписка(КонтрактЭкспорт.Действие));
		ФормаОтобразилась = ПриложениеТеста.ОжидатьОтображенияОбъекта(
			Тип("ТестируемаяФорма"), , , ПределОжиданияДействия());
		Если ФормаОтобразилась Тогда
			ЗаписатьСостояние("actionDone", "one list form of the requested object is displayed in the tested client");
		Иначе
			ЗаписатьСостояние("actionFailed", "the requested list form did not appear within the wait");
		КонецЕсли;
	Исключение
		ЗаписатьСостояние("actionFailed", "the navigation command was refused by the tested client");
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
Функция ПределОжиданияДействия()
	// Seconds the one controlled action may wait for its form to display.
	Возврат 60;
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
	Возврат Новый Файл(Путь).Существует();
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
		ЭтаФорма.Заголовок = ЗаголовокПрогона() + ": " + ПоследнееСостояние;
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
		Если Пара.Количество() <> 2
			ИЛИ НЕ ДобавитьПаруКонтракта(Контракт, СокрЛП(Пара[0]), Пара[1]) Тогда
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
	// Digits only, then the number: no exception is used as a type conversion here.
	Если ПустаяСтрока(Значение) ИЛИ НЕ СтрокаТолькоЦифры(Значение) Тогда
		Возврат Ложь;
	КонецЕсли;
	Порт = Число(Значение);
	Если Порт <= 0 Тогда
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
	// The run directory is the only place this run writes to. It must exist as a directory,
	// and the state and stop file names are derived from it - the contract carries no
	// arbitrary file paths at all.
	Если ПустаяСтрока(Каталог) Тогда
		Возврат Ложь;
	КонецЕсли;
	ПроверкаКаталога = Новый Файл(Каталог);
	Возврат ПроверкаКаталога.Существует() И ПроверкаКаталога.ЭтоКаталог();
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
	ЭтаФорма.Заголовок = ЗаголовокПрогона() + ": " + Состояние;
	Если КонтрактЭкспорт = Неопределено ИЛИ НЕ КонтрактЭкспорт.Свойство("КаталогПрогона") Тогда
		Возврат;
	КонецЕсли;
	// Every line carries the run key and the version this module actually holds, so a state
	// file is evidence of THIS run only and never trusted by its content alone.
	ОтметкаВремени = Формат(ТекущаяДатаСеанса(), "ДФ=yyyyMMddHHmmss");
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
		ЭтаФорма.Заголовок = ЗаголовокПрогона() + ": " + Состояние + " (state file unavailable)";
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
