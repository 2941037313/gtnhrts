package com.gtnhrts.compat.nei;

import codechicken.nei.recipe.GuiRecipeButton;
import codechicken.nei.recipe.IRecipeHandler;
import codechicken.nei.recipe.RecipeHandlerRef;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RecipeButtonLayoutTest {
    @Test void postCoordinatesFollowNativeButtonAfterLayout() {
        var ref = RecipeHandlerRef.of(Mockito.mock(IRecipeHandler.class), 0);
        var list = new java.util.ArrayList<GuiRecipeButton>();
        var nativeButton = new RtsRecipeButton(ref, 0, 0, false);
        list.add(nativeButton);
        RtsRecipeButtonHandler.addControls(list, ref, 166, 67, null);
        assertEquals(3, list.size());
        assertEquals(141, list.get(1).xPosition);
        assertEquals(49, list.get(1).yPosition);
        assertEquals(36, list.get(2).yPosition);
        nativeButton.xPosition = 162;
        nativeButton.yPosition = 49;
        for (int i = 1; i <= 2; i++) {
            var button = (RtsRecipeButton) list.get(i);
            button.xPosition += 37;
            button.yPosition += 120;
            button.updatePosition();
            assertEquals(149 + 37, button.xPosition);
            assertEquals(49 + 120 - (i - 1) * 13, button.yPosition);
            button.xPosition -= 37;
            button.yPosition -= 120;
            button.updatePosition();
            assertEquals(149, button.xPosition);
        }
        nativeButton.yPosition = 35;
        ((RtsRecipeButton) list.get(1)).updatePosition();
        assertEquals(35, list.get(1).yPosition);
    }

    @Test void selectionIsTheOnlyAddedButton() {
        var ref = RecipeHandlerRef.of(Mockito.mock(IRecipeHandler.class), 1);
        var nativeButton = new RtsRecipeButton(ref, 154, 49, false);
        var buttons = new java.util.ArrayList<GuiRecipeButton>(List.of(nativeButton));
        var selection = new RtsRecipeButton(ref, 0, 0, true);
        RtsRecipeButtonHandler.addControls(buttons, ref, 166, 67, selection);
        assertEquals(List.of(nativeButton, selection), buttons);
        assertEquals(141, selection.xPosition);
        assertEquals(49, selection.yPosition);
    }
}
