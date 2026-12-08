package fr.umontpellier.iut.discordbot.studysuite;

import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.utils.data.DataObject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReminderStreamServiceTest {
    @Test
    void theCardEditClearsTheTextAndSwitchesToComponentsV2() {
        DataObject edit = ReminderStreamService.asCard("### ⏰ Maths").toData();

        // Sans texte vidé ni drapeau, Discord refuse l'édition (400).
        assertEquals("", edit.getString("content"));
        assertEquals(Message.MessageFlag.IS_COMPONENTS_V2.getValue(), edit.getInt("flags"));
        assertTrue(edit.getArray("components").toString().contains("### ⏰ Maths"), edit.toString());
    }
}
