package com.ourserver.gamecore.common.item;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;

/**
 * Turns identification results into chat lines for {@link CustomItemTestCommand}.
 * Values read from an item are inserted unparsed, so tags hidden in a forged ID
 * are shown as text instead of being rendered.
 */
final class CustomItemDescriptions {

    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();

    private CustomItemDescriptions() {
    }

    static Component describe(CustomItemIdentification identification) {
        return switch (identification) {
            case CustomItemIdentification.NotCustom notCustom -> MINI_MESSAGE.deserialize(
                    "<gray>NotCustom</gray>: PDC에 GameCore 아이템 ID가 없습니다 (바닐라 아이템)");
            case CustomItemIdentification.Valid valid -> MINI_MESSAGE.deserialize(
                    "<green>Valid</green>: <id> v<version>",
                    Placeholder.unparsed("id", valid.definition().id()),
                    Placeholder.unparsed("version", String.valueOf(valid.definition().version())));
            case CustomItemIdentification.Outdated outdated -> MINI_MESSAGE.deserialize(
                    "<yellow>Outdated</yellow>: <id> 저장 버전 <stored>, 현재 버전 <current>",
                    Placeholder.unparsed("id", outdated.definition().id()),
                    Placeholder.unparsed("stored", String.valueOf(outdated.storedVersion())),
                    Placeholder.unparsed("current", String.valueOf(outdated.definition().version())));
            case CustomItemIdentification.Malformed malformed -> MINI_MESSAGE.deserialize(
                    "<red>Malformed</red>: ID 형식이 잘못됐거나 문자열이 아닙니다 (<raw>)",
                    Placeholder.unparsed("raw", malformed.rawId() == null ? "문자열 아님" : '"' + malformed.rawId() + '"'));
            case CustomItemIdentification.Unregistered unregistered -> MINI_MESSAGE.deserialize(
                    "<red>Unregistered</red>: 등록되지 않은 ID <id>",
                    Placeholder.unparsed("id", unregistered.id()));
            case CustomItemIdentification.MaterialMismatch mismatch -> MINI_MESSAGE.deserialize(
                    "<red>MaterialMismatch</red>: <id>의 재료는 <expected>인데 아이템은 <actual>입니다",
                    Placeholder.unparsed("id", mismatch.definition().id()),
                    Placeholder.unparsed("expected", mismatch.definition().baseMaterial().name()),
                    Placeholder.unparsed("actual", mismatch.actual().name()));
            case CustomItemIdentification.InvalidVersion invalid -> MINI_MESSAGE.deserialize(
                    "<red>InvalidVersion</red>: <id> 저장 버전 <stored>, 허용 범위 1~<current>",
                    Placeholder.unparsed("id", invalid.definition().id()),
                    Placeholder.unparsed("stored", invalid.storedVersion() == null ? "없음" : String.valueOf(invalid.storedVersion())),
                    Placeholder.unparsed("current", String.valueOf(invalid.definition().version())));
        };
    }
}
