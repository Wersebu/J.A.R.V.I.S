package com.jarvis.core.calendar;

import com.jarvis.core.google.GoogleException;
import com.jarvis.core.google.GoogleOAuth;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;

class GoogleNamedTargetTest {
    private static final String USER = "test-user";

    private final CalendarClient calendars = spy(new CalendarClient(mock(GoogleOAuth.class), "Europe/Warsaw"));
    private final TasksClient tasks = spy(new TasksClient(mock(GoogleOAuth.class)));

    @Test
    void exactCalendarIdOutranksADifferentCalendarWithTheSameDisplayName() {
        var primary = new CalendarClient.CalendarInfo("owner@example.test", "Osobisty", true, true, "owner");
        var shared = new CalendarClient.CalendarInfo("shared-id", "owner@example.test", false, true, "writer");
        doReturn(List.of(shared, primary)).when(calendars).calendars(USER);

        assertThat(calendars.chooseCalendars(USER, "owner@example.test", true)).containsExactly(primary);
        assertThat(calendars.chooseCalendars(USER, "", true)).containsExactly(primary);
        assertThat(calendars.chooseCalendars(USER, "", false)).containsExactly(shared, primary);
    }

    @Test
    void personalAndSharedCalendarsDoNotGetSelectedByAnAmbiguousPrefix() {
        var primary = new CalendarClient.CalendarInfo("owner@example.test", "Dom prywatny", true, true, "owner");
        var shared = new CalendarClient.CalendarInfo("shared-id", "Dom wspólny", false, true, "writer");
        doReturn(List.of(primary, shared)).when(calendars).calendars(USER);

        assertThatThrownBy(() -> calendars.chooseCalendars(USER, "Dom", true))
                .isInstanceOf(GoogleException.class).hasMessageContaining("Ambiguous calendar");
        assertThat(calendars.chooseCalendars(USER, "dom wspólny", true)).containsExactly(shared);
    }

    @Test
    void exactTaskListNameWinsOverEarlierPartialMatchAndPrefixesCannotSelectArbitrarily() {
        var shared = new TasksClient.TaskList("shared-id", "Zakupy wspólne");
        var personal = new TasksClient.TaskList("personal-id", "Zakupy");
        doReturn(List.of(shared, personal)).when(tasks).lists(USER);

        assertThat(tasks.chooseLists(USER, "zakupy")).containsExactly(personal);
        assertThat(tasks.chooseLists(USER, "shared-id")).containsExactly(shared);
        assertThat(tasks.chooseLists(USER, "")).containsExactly(shared, personal);
        assertThatThrownBy(() -> tasks.chooseLists(USER, "zaku"))
                .isInstanceOf(GoogleException.class).hasMessageContaining("Ambiguous task list");
    }

    @Test
    void duplicateCalendarNamesRequireExactIdRatherThanDefaultingToPrimary() {
        var primary = new CalendarClient.CalendarInfo("owner@example.test", "Rodzina", true, true, "owner");
        var shared = new CalendarClient.CalendarInfo("shared-id", "Rodzina", false, true, "writer");
        doReturn(List.of(primary, shared)).when(calendars).calendars(USER);

        assertThatThrownBy(() -> calendars.chooseCalendars(USER, "Rodzina", true))
                .isInstanceOf(GoogleException.class).hasMessageContaining("exact ID");
        assertThat(calendars.chooseCalendars(USER, "shared-id", true)).containsExactly(shared);
    }
}
