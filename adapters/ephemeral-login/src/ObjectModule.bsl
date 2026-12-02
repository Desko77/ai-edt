// AI-EDT ephemeral login adapter - object module.
// Copyright (C) 2026 Desko77 (https://github.com/Desko77)
// Licensed under AGPL-3.0-or-later
//
// The 1C side of the controlled ephemeral login adapter. This object module carries only the
// adapter contract version; all behavior lives in the default form's module. The processor
// writes nothing to profile or settings storage and reads none of it.

#Область ПрограммныйИнтерфейс

// The only adapter version this source answers to. The launching side must pass the same
// value in the launch contract, or the adapter refuses to touch anything.
//
// Возвращаемое значение:
//   Строка - версия адаптера.
Функция ВерсияАдаптера() Экспорт
	Возврат "13.ephemeral.1";
КонецФункции

#КонецОбласти
