package com.gtnhrts.compat.nei;

import com.gtnhrts.compat.nei.RtsRecipeButtonHandler.ButtonPosition;
import net.minecraft.client.gui.GuiButton;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RecipeButtonLayoutTest {
    private static GuiButton button(int x, int y) {
        return new GuiButton(0, x, y, 12, 12, "");
    }

    @Test
    void furnaceAndStackedHammerRecipesLetNeiPositionEachRow() {
        for (int height : List.of(65, 67)) {
            GuiButton overlay = button(0, 0);
            GuiButton favorite = button(0, 0);
            assertEquals(new ButtonPosition(0, 0),
                    ButtonPosition.forCard(166, height, List.of(overlay, favorite)));
            assertEquals(0, overlay.yPosition);
            assertEquals(0, favorite.yPosition);
        }
    }

    @Test
    void fixedAddonButtonsDoNotOverrideNeiAutoLayout() {
        assertEquals(new ButtonPosition(0, 0),
                ButtonPosition.forCard(166, 67, List.of(button(154, 48), button(0, 0), button(12, 9))));
    }

    @Test
    void olderNeiKeepsTheButtonAboveTheRightHandColumn() {
        assertEquals(new ButtonPosition(154, 23),
                ButtonPosition.forCard(166, 67, List.of(button(154, 49), button(154, 36), button(3, 2))));
        assertEquals(new ButtonPosition(141, 10),
                ButtonPosition.forCard(166, 28, List.of(button(154, 10))));
        assertEquals(new ButtonPosition(140, 49), ButtonPosition.forCard(152, 67, List.of()));
    }
}
