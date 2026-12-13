package com.mugime.kotodo.data;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;

import com.mugime.kotodo.elements.Todo;
import com.mugime.kotodo.notify.NotificationScheduler;
import com.mugime.kotodo.utils.DateUtils;
import com.mugime.kotodo.utils.RepeatRule;

import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The single entry point the UI uses to touch the database.
 *
 * <p>Reads are exposed as {@link LiveData} (Room does the threading); writes run on
 * a single background thread, which also serialises them. Every write re-arms the
 * pending reminders, so notifications can never drift away from the data.</p>
 */
public class TodoRepository {

    /** Result callback, always delivered on the main thread. */
    public interface Callback<T> {
        void onResult(T value);
    }

    private static volatile TodoRepository instance;

    private final Context appContext;
    private final KotodoDatabase db;
    private final TodoDao dao;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler mainThread = new Handler(Looper.getMainLooper());

    private TodoRepository(Context context) {
        this.appContext = context.getApplicationContext();
        this.db = KotodoDatabase.getInstance(this.appContext);
        this.dao = this.db.todoDao();
    }

    public static TodoRepository get(@NonNull Context context) {
        if (instance == null) {
            synchronized (TodoRepository.class) {
                if (instance == null) {
                    instance = new TodoRepository(context);
                }
            }
        }
        return instance;
    }

    // ------------------------------------------------------------------ reads

    public LiveData<List<Todo>> observeForDay(@NonNull LocalDate day) {
        return dao.observeForDay(day.toEpochDay());
    }

    public LiveData<List<Todo>> observeAll() {
        return dao.observeAll();
    }

    public LiveData<List<Todo>> observeCompleted() {
        return dao.observeCompleted();
    }

    public LiveData<List<String>> observeGroups() {
        return dao.observeGroups();
    }

    public LiveData<Todo> observeById(long id) {
        return dao.observeById(id);
    }

    /** One-shot read used by the edit screen; delivers {@code null} for a missing id. */
    public void loadById(long id, @NonNull Callback<Todo> callback) {
        io.execute(() -> {
            Todo todo = dao.findById(id);
            mainThread.post(() -> callback.onResult(todo));
        });
    }

    public void loadAll(@NonNull Callback<List<Todo>> callback) {
        io.execute(() -> {
            List<Todo> all = dao.loadAll();
            mainThread.post(() -> callback.onResult(all));
        });
    }

    // ----------------------------------------------------------------- writes

    public void insert(@NonNull Todo todo, @Nullable Callback<Long> callback) {
        io.execute(() -> {
            long id = dao.insert(todo);
            afterWrite();
            if (callback != null) {
                mainThread.post(() -> callback.onResult(id));
            }
        });
    }

    public void update(@NonNull Todo todo, @Nullable Runnable callback) {
        io.execute(() -> {
            db.runInTransaction(() -> {
                if (todo.completed && !todo.followUpCreated) {
                    LocalDate completionDay = todo.completedDate != null
                            ? todo.completedDate
                            : DateUtils.today();
                    Todo next = RepeatRule.nextOccurrence(todo, completionDay);
                    if (next != null) {
                        next.parentTodoId = todo.id;
                        dao.insert(next);
                        todo.followUpCreated = true;
                    }
                }
                dao.update(todo);
            });
            if (todo.completed || !todo.notify) {
                NotificationScheduler.cancel(appContext, todo.id);
            }
            afterWrite();
            postIfNeeded(callback);
        });
    }

    public void delete(@NonNull Todo todo, @Nullable Runnable callback) {
        io.execute(() -> {
            db.runInTransaction(() -> {
                if (todo.parentTodoId != null) {
                    Todo parent = dao.findById(todo.parentTodoId);
                    if (parent != null) {
                        parent.followUpCreated = false;
                        dao.update(parent);
                    }
                }
                dao.delete(todo);
            });
            NotificationScheduler.cancel(appContext, todo.id);
            afterWrite();
            postIfNeeded(callback);
        });
    }

    /** Bulk delete backing the "all" and "completed" screens' clear action. */
    public void deleteAll(@NonNull List<Todo> todos, @Nullable Runnable callback) {
        io.execute(() -> {
            db.runInTransaction(() -> {
                for (Todo todo : todos) {
                    if (todo.parentTodoId != null) {
                        Todo parent = dao.findById(todo.parentTodoId);
                        if (parent != null) {
                            parent.followUpCreated = false;
                            dao.update(parent);
                        }
                    }
                }
                dao.delete(todos);
            });
            for (Todo todo : todos) {
                NotificationScheduler.cancel(appContext, todo.id);
            }
            afterWrite();
            postIfNeeded(callback);
        });
    }

    /** Re-inserts a previously deleted todo, restoring parent's followUpCreated latch if applicable. */
    public void restore(@NonNull Todo todo) {
        io.execute(() -> {
            db.runInTransaction(() -> {
                if (todo.parentTodoId != null) {
                    Todo parent = dao.findById(todo.parentTodoId);
                    if (parent != null) {
                        parent.followUpCreated = true;
                        dao.update(parent);
                    }
                }
                dao.insert(todo);
            });
            afterWrite();
        });
    }

    /** Re-inserts previously deleted todos, keeping their identity so undo is a true restore. */
    public void restoreAll(@NonNull List<Todo> todos) {
        io.execute(() -> {
            db.runInTransaction(() -> {
                dao.insertAll(todos);
                for (Todo todo : todos) {
                    if (todo.parentTodoId != null) {
                        Todo parent = dao.findById(todo.parentTodoId);
                        if (parent != null && !parent.followUpCreated) {
                            parent.followUpCreated = true;
                            dao.update(parent);
                        }
                    }
                }
            });
            afterWrite();
        });
    }

    /**
     * Toggles 完了フラグ.
     *
     * <p>Completing sets 完了日 to the given day and, when the item repeats, inserts
     * the next occurrence - but only the first time this todo is completed.
     * {@link Todo#followUpCreated} is a one-way latch: un-completing only clears the
     * two completion fields and leaves the already generated follow-up alone (deleting
     * a todo the user may have started editing would be worse than a duplicate they
     * can remove), and re-completing the same todo afterward will not spawn a second
     * follow-up.</p>
     *
     * @param callback receives the newly created follow-up todo, or {@code null}.
     */
    public void setCompleted(@NonNull Todo todo, boolean completed, @NonNull LocalDate day,
                             @Nullable Callback<Todo> callback) {
        io.execute(() -> {
            // Read the latest row from the DB inside a single transaction so a stale
            // UI snapshot can never overwrite concurrent edits or the follow-up latch.
            Todo followUp = db.runInTransaction(() -> {
                Todo current = todo.id > 0 ? dao.findById(todo.id) : null;
                Todo edited = current != null ? current : todo.copy();
                edited.completed = completed;
                edited.completedDate = completed ? day : null;

                Todo created = null;
                if (completed && !edited.followUpCreated) {
                    Todo next = RepeatRule.nextOccurrence(edited, day);
                    if (next != null) {
                        next.parentTodoId = edited.id;
                        long id = dao.insert(next);
                        next.id = id;
                        created = next;
                        edited.followUpCreated = true;
                    }
                }
                dao.update(edited);
                return created;
            });
            if (completed) {
                NotificationScheduler.cancel(appContext, todo.id);
            }
            afterWrite();

            if (callback != null) {
                mainThread.post(() -> callback.onResult(followUp));
            }
        });
    }

    /**
     * Bulk insert used by the CSV importer.
     *
     * @param replaceExisting when true the table is cleared first, so the file becomes
     *                        the complete new state instead of being merged in.
     * @param callback        receives the number of rows written.
     */
    public void importTodos(@NonNull List<Todo> todos, boolean replaceExisting,
                            @Nullable Callback<Integer> callback) {
        io.execute(() -> {
            db.runInTransaction(() -> {
                if (replaceExisting) {
                    dao.deleteAll();
                }
                dao.insertAll(todos);
            });
            afterWrite();
            if (callback != null) {
                mainThread.post(() -> callback.onResult(todos.size()));
            }
        });
    }

    /** Runs {@code work} on the repository's background thread. */
    public void runInBackground(@NonNull Runnable work) {
        io.execute(work);
    }

    private void afterWrite() {
        NotificationScheduler.rescheduleAll(appContext, DateUtils.today());
    }

    private void postIfNeeded(@Nullable Runnable callback) {
        if (callback != null) {
            mainThread.post(callback);
        }
    }
}
