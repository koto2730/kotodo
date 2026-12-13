package com.mugime.kotodo.ui.list;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.mugime.kotodo.elements.Priority;
import com.mugime.kotodo.elements.Todo;

import org.junit.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Unit tests for {@link ListMode} bulk-delete support and {@link ListOptions} filtering. */
public class ListOptionsTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 7, 25);

    @Test
    public void bulkDeleteIsSupportedOnAllAndCompletedModesOnly() {
        assertFalse(ListMode.TODAY.supportsBulkDelete());
        assertTrue(ListMode.ALL.supportsBulkDelete());
        assertTrue(ListMode.COMPLETED.supportsBulkDelete());
    }

    @Test
    public void unfilteredOptionsMatchEveryTodoForAllClear() {
        List<Todo> todos = sampleTodos();
        ListOptions options = new ListOptions();

        assertFalse(options.isFiltering());
        assertEquals(todos.size(), filter(todos, options).size());
    }

    @Test
    public void viewerModeAndSortDoNotCountAsFiltering() {
        ListOptions options = new ListOptions();
        options.viewerMode = true;
        options.sortKey = ListOptions.SortKey.TITLE;
        options.ascending = false;

        assertFalse(options.isFiltering());
        assertEquals(sampleTodos().size(), filter(sampleTodos(), options).size());
    }

    @Test
    public void groupFilterSelectsOnlyMatchingDisplayedTodos() {
        List<Todo> todos = sampleTodos();
        ListOptions options = new ListOptions();
        options.groups.add("Work");

        assertTrue(options.isFiltering());
        List<Todo> visible = filter(todos, options);
        assertEquals(2, visible.size());
        for (Todo todo : visible) {
            assertEquals("Work", todo.groupName);
        }
    }

    @Test
    public void combinedFiltersAndResetRestoreAllTodos() {
        List<Todo> todos = sampleTodos();
        ListOptions options = new ListOptions();
        options.groups.add("Work");
        options.priorities.add(Priority.HighPriority);
        options.hideCompleted = true;

        assertTrue(options.isFiltering());
        List<Todo> visible = filter(todos, options);
        assertEquals(1, visible.size());
        assertEquals("Work open high", visible.get(0).title);

        options.clearFilters();
        assertFalse(options.isFiltering());
        assertEquals(todos.size(), filter(todos, options).size());
    }

    @Test
    public void noGroupFilterMatchesOnlyUngroupedTodos() {
        List<Todo> todos = sampleTodos();
        ListOptions options = new ListOptions();
        options.groups.add(ListOptions.NO_GROUP);

        assertTrue(options.isFiltering());
        List<Todo> visible = filter(todos, options);
        assertEquals(1, visible.size());
        assertEquals("Ungrouped future", visible.get(0).title);
    }

    @Test
    public void timeFilterLimitsVisibleTodos() {
        List<Todo> todos = sampleTodos();
        ListOptions options = new ListOptions();
        options.timeFilter = ListOptions.TimeFilter.FUTURE;

        assertTrue(options.isFiltering());
        List<Todo> visible = filter(todos, options);
        assertEquals(1, visible.size());
        assertEquals("Ungrouped future", visible.get(0).title);
    }

    private static List<Todo> filter(List<Todo> todos, ListOptions options) {
        List<Todo> result = new ArrayList<>();
        for (Todo todo : todos) {
            if (options.matches(todo, TODAY)) {
                result.add(todo);
            }
        }
        return result;
    }

    private static List<Todo> sampleTodos() {
        Todo workOpen = new Todo("Work open high", null);
        workOpen.id = 1L;
        workOpen.groupName = "Work";
        workOpen.priority = Priority.HighPriority;
        workOpen.dueDate = TODAY;

        Todo workDone = new Todo("Work done high", null);
        workDone.id = 2L;
        workDone.groupName = "Work";
        workDone.priority = Priority.HighPriority;
        workDone.completed = true;
        workDone.completedDate = TODAY;

        Todo homeLow = new Todo("Home low", null);
        homeLow.id = 3L;
        homeLow.groupName = "Home";
        homeLow.priority = Priority.LowPriority;

        Todo ungroupedFuture = new Todo("Ungrouped future", null);
        ungroupedFuture.id = 4L;
        ungroupedFuture.dueDate = TODAY.plusDays(3);

        return Arrays.asList(workOpen, workDone, homeLow, ungroupedFuture);
    }
}
