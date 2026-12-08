package com.neon.notes;

import android.app.Activity;
import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.format.DateUtils;
import android.text.method.PasswordTransformationMethod;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.neon.notes.core.Model;
import com.neon.notes.core.VaultCrypto;
import com.neon.notes.core.VaultCrypto.Header;
import com.neon.notes.vault.VaultAuthController;
import com.neon.notes.vault.VaultBiometric;
import com.neon.notes.vault.VaultRepository;
import com.neon.notes.vault.VaultSession;
import com.neon.notes.vault.VaultStorageException;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Dedicated, Vault-only UI. It never reads or writes NeonApp.store. */
@SuppressLint({"SetTextI18n", "ViewConstructor"})
final class VaultScreen extends FrameLayout {
    interface Host {
        void openVaultEditor(Model.Note note, String recordId, boolean fresh);
        void closeVaultScreen();
        void lockVaultSession();
    }

    private enum Page { LOADING, SETUP, UNLOCK, HOME, TRASH }
    private final Activity activity;
    private final NeonApp app;
    private final Palette pal;
    private final VaultAuthController auth;
    private final Host host;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
    private final LinearLayout shell;
    private final LinearLayout body;
    private final TextView barTitle;
    private final LinearLayout barActions;
    private final ScrollView scroll;
    private final Widgets.GlassButton fab;
    private int insetBottom;
    private Header header;
    private Page page = Page.LOADING;
    private VaultBiometric.Availability bioAvailability;
    private EditText password, confirmation, search;
    private TextView bioButton, status;
    private Sheets.Sheet securitySheet, formSheet;
    private boolean listLoaded;
    private final List<NoteRow> loaded = new ArrayList<>();
    private volatile boolean disposed;

    VaultScreen(Activity activity, NeonApp app, Palette pal, VaultAuthController auth, Host host) {
        super(activity);
        this.activity = activity; this.app = app; this.pal = pal; this.auth = auth; this.host = host;
        setBackgroundColor(pal.bg);
        setFocusableInTouchMode(true);
        shell = new LinearLayout(activity); shell.setOrientation(LinearLayout.VERTICAL);
        shell.setPadding(Fx.dpi(16), Fx.dpi(10), Fx.dpi(16), 0);
        addView(shell, new LayoutParams(-1, -1));
        // top bar: glass back button, page title, and (on the notes page) trash / lock / security actions
        LinearLayout bar = new LinearLayout(activity); bar.setGravity(Gravity.CENTER_VERTICAL);
        Widgets.GlassButton back = new Widgets.GlassButton(activity, pal, Icons.BACK, 52).flat().desc("Back");
        back.setOnClickListener(v -> handleBack());
        bar.addView(back);
        barTitle = Widgets.text(activity, "Vault", 26, pal.text, Fx.semibold);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(0, -2, 1f); tl.leftMargin = Fx.dpi(10); bar.addView(barTitle, tl);
        barActions = new LinearLayout(activity); barActions.setGravity(Gravity.CENTER_VERTICAL);
        bar.addView(barActions);
        shell.addView(bar);
        scroll = new ScrollView(activity); scroll.setFillViewport(true); scroll.setClipToPadding(false); scroll.setVerticalScrollBarEnabled(false);
        body = new LinearLayout(activity); body.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(body, new ScrollView.LayoutParams(-1, -2));
        shell.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));
        // floating "new note" glass button, same control as the compose button on the main notes screen
        fab = new Widgets.GlassButton(activity, pal, Icons.COMPOSE, 68).desc("New note").frosted(scroll);
        fab.setOnClickListener(v -> newNote());
        LayoutParams fl = new LayoutParams(Fx.dpi(68), Fx.dpi(68), Gravity.BOTTOM | Gravity.END);
        fl.rightMargin = Fx.dpi(18); fl.bottomMargin = Fx.dpi(18);
        fab.setVisibility(GONE);
        addView(fab, fl);
        setOnApplyWindowInsetsListener((v, w) -> {
            int[] i = Compat.insets(w);
            int widthDp = getResources().getConfiguration().screenWidthDp;
            int side = Math.max(Fx.dpi(16), (Fx.dpi(widthDp) - Fx.dpi(640)) / 2);   // keep content in a readable column on tablets
            shell.setPadding(i[0] + side, i[1] + Fx.dpi(10), i[2] + side, 0);
            LayoutParams f = (LayoutParams) fab.getLayoutParams();
            f.rightMargin = i[2] + side; f.bottomMargin = i[3] + Fx.dpi(18);
            fab.setLayoutParams(f);
            insetBottom = i[3];
            applyBodyPadding();
            return w;
        });
        showLoading("Checking Vault…");
        inspectVault();
    }

    /** Clears the page body and sets up the top bar, floating button and padding for the current page. */
    private void resetBody() {
        body.removeAllViews();
        boolean home = page == Page.HOME;
        barTitle.setText(page == Page.TRASH ? "Trash" : "Vault");
        barActions.removeAllViews();
        if (home) {
            addBarAction(Icons.TRASH, "Vault trash", false, () -> { page = Page.TRASH; renderTrash(); refreshNotes(); });
            addBarAction(Icons.UNLOCK, "Lock Vault", true, () -> host.lockVaultSession());
            addBarAction(Icons.SETTINGS, "Vault security", false, () -> openSecuritySheet());
        }
        fab.setVisibility(home ? VISIBLE : GONE);
        applyBodyPadding();
    }

    private void applyBodyPadding() {
        boolean home = page == Page.HOME;
        body.setPadding(0, Fx.dpi(home ? 12 : 22), 0, Fx.dpi(home ? 120 : 32) + insetBottom);
    }

    private void addBarAction(int icon, String description, boolean active, Runnable click) {
        Widgets.GlassButton g = new Widgets.GlassButton(activity, pal, icon, 48).flat().desc(description);
        g.setActive(active);
        g.setOnClickListener(v -> click.run());
        barActions.addView(g, new LinearLayout.LayoutParams(Fx.dpi(48), Fx.dpi(48)));
    }

    private void newNote() {
        Model.Note note = new Model.Note(); note.category = "Vault"; host.openVaultEditor(note, null, true);
    }

    private void inspectVault() {
        if (app.vaultSession != null && app.vaultSession.isUnlocked()) {
            page = Page.HOME; renderHome(); refreshNotes(); return;
        }
        io.execute(() -> {
            Header found = null; VaultStorageException failure = null;
            try (VaultRepository repository = VaultRepository.open(activity)) { found = repository.loadHeader(); }
            catch (VaultStorageException e) { failure = e; }
            final Header result = found; final VaultStorageException error = failure;
            main.post(() -> {
                if (isFinishing()) return;
                if (error == null) { header = result; page = Page.UNLOCK; showUnlock(); preflightBiometric(); }
                else if (error.kind() == VaultStorageException.Kind.NOT_INITIALIZED) { header = null; page = Page.SETUP; showSetup(); }
                else { page = Page.UNLOCK; showLoading(messageFor(error)); }
            });
        });
    }

    private boolean isFinishing() { return activity.isFinishing() || activity.isDestroyed(); }

    private void showLoading(String message) {
        resetBody(); addHeading("Vault", "Your private notes stay encrypted on this device.");
        TextView t = text(message, 15, pal.muted, Fx.regular); t.setGravity(Gravity.CENTER); body.addView(t, new LinearLayout.LayoutParams(-1, -2));
    }

    private void showSetup() {
        password = null; confirmation = null; resetBody();
        addHeading("Create your Vault", "A separate encrypted space for notes you want to keep private.");
        addFieldLabel("Vault password");
        password = passwordField("Enter a password"); body.addView(password, fieldLayout());
        body.addView(showPasswordRow(password));
        addFieldLabel("Confirm password");
        confirmation = passwordField("Enter it again"); body.addView(confirmation, fieldLayout());
        body.addView(showPasswordRow(confirmation));
        addNotice("Use 1–1024 characters. Passwords are normalized by the Vault cryptography. The two entries must match exactly.", false);
        addNotice("If you forget this password, existing Vault notes cannot be recovered.", true);
        status = text("", 13.5f, pal.danger, Fx.medium); LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-1, -2); sl.topMargin = Fx.dpi(10); body.addView(status, sl);
        TextView create = action("Create Vault", true); LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(-1, Fx.dpi(56)); cl.topMargin = Fx.dpi(16); body.addView(create, cl);
        create.setOnClickListener(v -> createVault());
        addSecondary("Cancel", () -> host.closeVaultScreen());
    }

    private void createVault() {
        char[] first = password.getText().toString().toCharArray();
        char[] second = confirmation.getText().toString().toCharArray();
        if (first.length < 1 || first.length > VaultCrypto.MAX_PASSWORD_CHARS) { setStatus("Enter a password from 1 to " + VaultCrypto.MAX_PASSWORD_CHARS + " characters."); wipe(first); wipe(second); return; }
        if (!java.util.Arrays.equals(first, second)) { setStatus("The passwords do not match."); wipe(first); wipe(second); return; }
        status.setText("Creating encrypted Vault…");
        final long lifecycleTicket = app.vaultLifecycleGate.beginAuthentication();
        if (lifecycleTicket == VaultLifecycleGate.NO_TICKET) { wipe(first); wipe(second); setStatus("The Vault is locking. Try again when the app is active."); return; }
        auth.setup(first, second, result -> {
            wipe(first); wipe(second);
            if (disposed || !app.vaultLifecycleGate.accepts(lifecycleTicket)) { if (result.isSuccess()) result.value().lock(); return; }
            if (result.isSuccess()) authenticated(result.value(), lifecycleTicket);
            else { setStatus(messageFor(result.status())); }
        });
        wipe(first); wipe(second);
    }

    private void showUnlock() {
        password = null; resetBody();
        addHeading("Unlock your Vault", "Your encrypted notes are available after authentication.");
        addFieldLabel("Vault password");
        password = passwordField("Enter your Vault password"); body.addView(password, fieldLayout()); body.addView(showPasswordRow(password));
        status = text("", 13.5f, pal.danger, Fx.medium); LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-1, -2); sl.topMargin = Fx.dpi(8); body.addView(status, sl);
        TextView unlock = action("Unlock", true); LinearLayout.LayoutParams ul = new LinearLayout.LayoutParams(-1, Fx.dpi(56)); ul.topMargin = Fx.dpi(14); body.addView(unlock, ul);
        unlock.setOnClickListener(v -> unlockPassword());
        bioButton = action("Unlock with biometrics", false); bioButton.setVisibility(GONE);
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-1, Fx.dpi(52)); bl.topMargin = Fx.dpi(10); body.addView(bioButton, bl);
        bioButton.setOnClickListener(v -> unlockBiometric());
        addSecondary("Cancel", () -> host.closeVaultScreen());
        password.setOnEditorActionListener((v, actionId, event) -> { unlockPassword(); return true; });
    }

    private void preflightBiometric() {
        if (header == null || !header.hasBiometric()) return;
        io.execute(() -> {
            VaultBiometric.Availability availability = VaultBiometric.preflight(activity, header);
            main.post(() -> {
                bioAvailability = availability;
                if (bioButton != null && !isFinishing()) bioButton.setVisibility(availability == VaultBiometric.Availability.AVAILABLE ? VISIBLE : GONE);
            });
        });
    }

    private void unlockPassword() {
        if (password == null) return;
        char[] copy = password.getText().toString().toCharArray();
        if (copy.length == 0 || copy.length > VaultCrypto.MAX_PASSWORD_CHARS) { wipe(copy); setStatus("Enter your Vault password."); return; }
        status.setText("Unlocking…");
        final long lifecycleTicket = app.vaultLifecycleGate.beginAuthentication();
        if (lifecycleTicket == VaultLifecycleGate.NO_TICKET) { wipe(copy); setStatus("The Vault is locking. Try again when the app is active."); return; }
        auth.unlockWithPassword(copy, result -> {
            wipe(copy);
            if (disposed || !app.vaultLifecycleGate.accepts(lifecycleTicket)) { if (result.isSuccess()) result.value().lock(); return; }
            if (result.isSuccess()) authenticated(result.value(), lifecycleTicket);
            else setStatus(messageFor(result.status()));
        });
        wipe(copy);
    }

    private void unlockBiometric() {
        if (bioAvailability != VaultBiometric.Availability.AVAILABLE || header == null) return;
        status.setText("Waiting for biometric authentication…");
        final long lifecycleTicket = app.vaultLifecycleGate.beginAuthentication();
        if (lifecycleTicket == VaultLifecycleGate.NO_TICKET) { setStatus("The Vault is locking. Try again when the app is active."); return; }
        auth.unlockWithBiometrics(activity, "Unlock Vault", result -> {
            if (disposed || !app.vaultLifecycleGate.accepts(lifecycleTicket)) { if (result.isSuccess()) result.value().lock(); return; }
            if (result.isSuccess()) { authenticated(result.value(), lifecycleTicket); return; }
            setStatus(messageFor(result.status()));
            if (result.status() == VaultAuthController.Status.BIOMETRIC_KEY_INVALIDATED
                    || result.status() == VaultAuthController.Status.BIOMETRIC_UNAVAILABLE
                    || result.status() == VaultAuthController.Status.BIOMETRIC_LOCKED_OUT) {
                bioAvailability = null;
                if (bioButton != null) bioButton.setVisibility(GONE);
            }
        });
    }

    private void authenticated(VaultSession session, long lifecycleTicket) {
        if (session == null || !app.vaultLifecycleGate.accepts(lifecycleTicket)) {
            if (session != null) session.lock();
            return;
        }
        app.vaultSession = session; clearPasswordFields(); page = Page.HOME;
        renderHome(); refreshNotes(); loadHeaderForSession();
        if (app.consumeVaultLifecycleSaveFailure()) Toast.makeText(activity,
                "The last background save did not finish. Your most recent saved version remains available.", Toast.LENGTH_LONG).show();
    }

    private void renderHome() {
        resetBody(); listLoaded = false;
        LinearLayout box = new LinearLayout(activity); box.setGravity(Gravity.CENTER_VERTICAL);
        box.setBackground(cardBg(26)); box.setPadding(Fx.dpi(8), 0, Fx.dpi(18), 0);
        Widgets.GlassButton magnifier = new Widgets.GlassButton(activity, pal, Icons.SEARCH, 40).flat(); magnifier.setClickable(false);
        box.addView(magnifier, new LinearLayout.LayoutParams(Fx.dpi(40), Fx.dpi(40)));
        search = new EditText(activity); search.setSingleLine(true); search.setHint("Search titles on this device"); search.setTextColor(pal.text); search.setHintTextColor(pal.muted);
        search.setBackground(null); search.setTextSize(16); search.setTypeface(Fx.medium); search.setPadding(Fx.dpi(6), 0, 0, 0);
        box.addView(search, new LinearLayout.LayoutParams(0, -1, 1f));
        body.addView(box, new LinearLayout.LayoutParams(-1, Fx.dpi(52)));
        search.addTextChangedListener(new TextWatcher() { @Override public void beforeTextChanged(CharSequence s,int a,int c,int f){} @Override public void onTextChanged(CharSequence s,int a,int before,int count){ renderRows(); } @Override public void afterTextChanged(Editable e){} });
        status = text("Loading notes…", 13.5f, pal.muted, Fx.regular); LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-1,-2); sl.topMargin=Fx.dpi(16); sl.leftMargin=Fx.dpi(4); body.addView(status,sl);
        rows = new LinearLayout(activity); rows.setOrientation(LinearLayout.VERTICAL); LinearLayout.LayoutParams rl=new LinearLayout.LayoutParams(-1,-2); rl.topMargin=Fx.dpi(6); body.addView(rows,rl);
        TextView privateHint = text("Titles are decrypted only while the Vault is unlocked; no plaintext index is saved.", 12, pal.muted, Fx.regular); privateHint.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams hl = new LinearLayout.LayoutParams(-1,-2); hl.topMargin=Fx.dpi(14); body.addView(privateHint,hl);
    }

    private LinearLayout rows;

    private void renderTrash() {
        search = null; resetBody(); listLoaded = false;
        TextView intro = text("Restore a note or permanently remove its encrypted record.", 14.5f, pal.muted, Fx.regular); body.addView(intro, new LinearLayout.LayoutParams(-1, -2));
        addNotice("Permanent deletion removes the encrypted record from app storage. Flash storage may retain physical remnants.", true);
        status = text("Loading trash…", 13.5f, pal.muted, Fx.regular); LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-1,-2); sl.topMargin=Fx.dpi(16); sl.leftMargin=Fx.dpi(4); body.addView(status,sl);
        rows = new LinearLayout(activity); rows.setOrientation(LinearLayout.VERTICAL); LinearLayout.LayoutParams rl=new LinearLayout.LayoutParams(-1,-2); rl.topMargin=Fx.dpi(6); body.addView(rows,rl);
    }

    private void loadHeaderForSession() {
        VaultSession session=app.vaultSession; if(session==null)return;
        io.execute(()->{
            Header found=null;String error=null;
            try{found=session.repository().loadHeader();}catch(Exception e){error=messageFor(e);}
            final Header result=found;final String problem=error;
            main.post(()->{if(disposed||app.vaultSession!=session)return;if(problem!=null)setStatus(problem);else{header=result;updateSecurityOptions();}});
        });
    }

    private void updateSecurityOptions() {
        if (securitySheet != null && securitySheet.dialog.isShowing()) openSecuritySheet();
    }

    private void openSecuritySheet() {
        if (securitySheet != null) securitySheet.dismiss();
        final Sheets.Sheet s = Sheets.sheet(activity, pal, "Vault security");
        securitySheet = s;
        if (header == null) {
            TextView t = text("Loading Vault security settings…", 14, pal.muted, Fx.regular); t.setPadding(0, Fx.dpi(4), 0, Fx.dpi(12)); s.add(t);
        } else {
            final boolean enabled = header.hasBiometric();
            s.row(Icons.LOCK, "Change Vault password", null, () -> changePasswordDialog(), false);
            s.row(Icons.UNLOCK, enabled ? "Turn off biometric unlock" : "Set up biometric unlock",
                    enabled ? "Password access always remains available" : "Unlock with your fingerprint or face", () -> {
                if (enabled) Sheets.confirm(activity, pal, "Turn off biometric unlock?", "Password access will remain available.", "Continue", false, () -> reauthPassword(true));
                else reauthPassword(false);
            }, false);
        }
        s.dialog.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        s.show();
    }

    private void reauthPassword(boolean disable) {
        final Sheets.Sheet s = new Sheets.Sheet(activity, pal, disable ? "Confirm password" : "Verify your Vault password", true);
        final EditText field = passwordField("Vault password");
        addSheetField(s, field);
        sheetButtons(s, "Continue", () -> {
            char[] secret = field.getText().toString().toCharArray();
            if (secret.length == 0 || secret.length > VaultCrypto.MAX_PASSWORD_CHARS) { wipe(secret); toast("Enter your Vault password."); return; }
            s.dismiss();
            if (disable) disableBiometrics(secret); else enrollBiometrics(secret);
            wipe(secret);
        });
        showFormSheet(s, field);
    }

    private void enrollBiometrics(char[] passwordCopy) {
        auth.enrollBiometrics(activity,passwordCopy,"Enable biometric Vault unlock",result->{
            wipe(passwordCopy);
            if(result.isSuccess()){toast("Biometric unlock is enabled.");loadHeaderForSession();}
            else toast(messageFor(result.status()));
        });
    }

    private void disableBiometrics(char[] passwordCopy) {
        auth.disableBiometrics(passwordCopy,result->{
            wipe(passwordCopy);
            if(result.isSuccess()){toast("Biometric unlock is off. Password access remains available.");loadHeaderForSession();}
            else toast(messageFor(result.status()));
        });
    }

    private void changePasswordDialog() {
        final Sheets.Sheet s = new Sheets.Sheet(activity, pal, "Change Vault password", true);
        final EditText old = passwordField("Current Vault password"), next = passwordField("New Vault password"), confirm = passwordField("Confirm new password");
        addSheetField(s, old); addSheetField(s, next); addSheetField(s, confirm);
        sheetButtons(s, "Change", () -> {
            char[] a = old.getText().toString().toCharArray(), b = next.getText().toString().toCharArray(), c = confirm.getText().toString().toCharArray();
            if (b.length == 0 || b.length > VaultCrypto.MAX_PASSWORD_CHARS) { toast("Use 1–" + VaultCrypto.MAX_PASSWORD_CHARS + " characters for the new password."); wipe(a); wipe(b); wipe(c); return; }
            if (!java.util.Arrays.equals(b, c)) { toast("The new passwords do not match."); wipe(a); wipe(b); wipe(c); return; }
            s.dismiss();
            auth.changePassword(a, b, c, VaultCrypto.DEFAULT_ITERATIONS, result -> { toast(result.isSuccess() ? "Vault password changed." : messageFor(result.status())); });
            wipe(a); wipe(b); wipe(c);
        });
        showFormSheet(s, old);
    }

    private void addSheetField(Sheets.Sheet s, EditText field) {
        LinearLayout.LayoutParams lp = fieldLayout(); lp.bottomMargin = Fx.dpi(10); field.setLayoutParams(lp); s.add(field);
    }

    private void sheetButtons(final Sheets.Sheet s, String okLabel, Runnable ok) {
        LinearLayout row = new LinearLayout(activity); row.setGravity(Gravity.END); row.setPadding(0, Fx.dpi(6), 0, 0);
        row.addView(Sheets.button(activity, pal, "Cancel", false, false, () -> s.dismiss()));
        row.addView(Widgets.space(activity, 8));
        row.addView(Sheets.button(activity, pal, okLabel, true, false, ok));
        s.add(row);
    }

    private void showFormSheet(Sheets.Sheet s, EditText focus) {
        formSheet = s;
        s.dialog.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        s.dialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE | android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        s.show();
        focus.requestFocus();
    }

    private void dismissSheets() {
        if (securitySheet != null) securitySheet.dismiss();
        if (formSheet != null) formSheet.dismiss();
        securitySheet = null; formSheet = null;
    }

    private void toast(String message){Toast.makeText(activity,message,Toast.LENGTH_LONG).show();}

    void refreshNotes() {
        VaultSession session = app.vaultSession;
        if (session == null || !session.isUnlocked()) return;
        final boolean trash = page == Page.TRASH;
        io.execute(() -> {
            List<NoteRow> result = new ArrayList<>(); String error = null;
            try {
                VaultRepository repository = session.repository();
                List<String> ids = trash ? repository.listTrashIds() : repository.listNoteIds();
                for (String id : ids) { Model.Note note = trash ? repository.loadTrashed(id) : repository.load(id); result.add(new NoteRow(id, note)); }
            } catch (Exception e) { error = messageFor(e); }
            final String problem = error;
            main.post(() -> {
                if (isFinishing() || app.vaultSession != session || page == Page.LOADING) return;
                if (trash != (page == Page.TRASH)) return;   // the page changed while loading; its own refresh follows
                loaded.clear(); loaded.addAll(result);
                if (problem != null) setStatus(problem); else { listLoaded = true; renderRows(); }
            });
        });
    }

    private void renderRows() {
        if (rows == null || !listLoaded) return;
        rows.removeAllViews();
        String query = search == null ? "" : search.getText().toString().trim().toLowerCase(Locale.ROOT);
        int count = 0;
        for (NoteRow row : loaded) {
            String title = row.note.title(); if (title.isEmpty()) title = "Untitled note";
            if (!title.toLowerCase(Locale.ROOT).contains(query)) continue;
            count++;
            LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(-1, -2); cl.bottomMargin = Fx.dpi(10);
            if (page == Page.HOME) {
                LinearLayout card = noteCard(row, title);
                Widgets.GlassButton moveToTrash = new Widgets.GlassButton(activity, pal, Icons.TRASH, 44).flat().desc("Move to Trash");
                card.addView(moveToTrash, new LinearLayout.LayoutParams(Fx.dpi(44), Fx.dpi(44)));
                moveToTrash.setOnClickListener(v -> moveNoteToTrashFromButton(row.id));
                card.setOnClickListener(v -> host.openVaultEditor(row.note, row.id, false));
                rows.addView(new VaultSwipeFrame(row.id, card), cl);
            } else {
                LinearLayout card = trashCard(row, title);
                LinearLayout controls = new LinearLayout(activity); controls.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
                TextView restore = chipButton("Restore", pal.text, pal.chip), delete = chipButton("Delete", pal.danger, Fx.alpha(pal.danger, 0.14f));
                controls.addView(restore);
                LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(-2, -2); dl.leftMargin = Fx.dpi(8); controls.addView(delete, dl);
                LinearLayout.LayoutParams ctl = new LinearLayout.LayoutParams(-1, -2); ctl.topMargin = Fx.dpi(12); card.addView(controls, ctl);
                rows.addView(card, cl);
                restore.setOnClickListener(v -> mutateTrash(row.id, false));
                delete.setOnClickListener(v -> confirmDelete(row));
            }
        }
        if (status != null) status.setText("");
        if (count == 0) {
            if (!query.isEmpty()) rows.addView(emptyState(Icons.SEARCH, "No matching notes", "Nothing in the Vault has that title."));
            else if (page == Page.HOME) rows.addView(emptyState(Icons.LOCK, "No Vault notes yet", "Tap the new note button to write your first private note."));
            else rows.addView(emptyState(Icons.TRASH, "Vault trash is empty", "Notes you move to the trash appear here."));
        }
    }

    private GradientDrawable cardBg(float radiusDp) {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{pal.cardHi, pal.card});
        g.setCornerRadius(Fx.dp(radiusDp)); g.setStroke(Fx.dpi(1), pal.rimLo);
        return g;
    }

    private LinearLayout noteCard(NoteRow row, String title) {
        LinearLayout card = new LinearLayout(activity); card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(Fx.dpi(20), Fx.dpi(14), Fx.dpi(10), Fx.dpi(14)); card.setMinimumHeight(Fx.dpi(78));
        card.setBackground(cardBg(28)); card.setClickable(true); Widgets.press(card);
        LinearLayout col = new LinearLayout(activity); col.setOrientation(LinearLayout.VERTICAL);
        TextView t = text(title, 18, pal.text, Fx.semibold); t.setSingleLine(true); t.setEllipsize(TextUtils.TruncateAt.END); col.addView(t);
        LinearLayout.LayoutParams ml = new LinearLayout.LayoutParams(-2, -2); ml.topMargin = Fx.dpi(4); col.addView(metaView(row), ml);
        card.addView(col, new LinearLayout.LayoutParams(0, -2, 1f));
        return card;
    }

    private LinearLayout trashCard(NoteRow row, String title) {
        LinearLayout card = new LinearLayout(activity); card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(Fx.dpi(20), Fx.dpi(16), Fx.dpi(16), Fx.dpi(14)); card.setBackground(cardBg(28));
        TextView t = text(title, 18, pal.text, Fx.semibold); t.setSingleLine(true); t.setEllipsize(TextUtils.TruncateAt.END); card.addView(t);
        LinearLayout.LayoutParams ml = new LinearLayout.LayoutParams(-2, -2); ml.topMargin = Fx.dpi(4); card.addView(metaView(row), ml);
        return card;
    }

    private TextView metaView(NoteRow row) {
        int pages = row.note.pages.size();
        return text(dateLabel(row.note.modified) + (pages > 1 ? "  ·  " + pages + " pages" : ""), 13, pal.muted, Fx.medium);
    }

    private String dateLabel(long t) {
        if (DateUtils.isToday(t)) return android.text.format.DateFormat.getTimeFormat(activity).format(new Date(t));
        Calendar now = Calendar.getInstance(), then = Calendar.getInstance(); then.setTimeInMillis(t);
        return new SimpleDateFormat(now.get(Calendar.YEAR) == then.get(Calendar.YEAR) ? "MMM d" : "MMM d, yyyy", Locale.getDefault()).format(new Date(t));
    }

    private View emptyState(int icon, String title, String subtitle) {
        LinearLayout l = new LinearLayout(activity); l.setOrientation(LinearLayout.VERTICAL); l.setGravity(Gravity.CENTER_HORIZONTAL);
        l.setPadding(Fx.dpi(24), Fx.dpi(56), Fx.dpi(24), Fx.dpi(24));
        Widgets.GlassButton g = new Widgets.GlassButton(activity, pal, icon, 72); g.setClickable(false);
        l.addView(g, new LinearLayout.LayoutParams(Fx.dpi(72), Fx.dpi(72)));
        TextView t = text(title, 17, pal.text, Fx.semibold); t.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-2, -2); tl.topMargin = Fx.dpi(18); l.addView(t, tl);
        TextView s = text(subtitle, 14, pal.muted, Fx.regular); s.setGravity(Gravity.CENTER); s.setLineSpacing(0, 1.12f);
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-2, -2); sl.topMargin = Fx.dpi(6); l.addView(s, sl);
        return l;
    }

    private void moveNoteToTrashFromButton(String id) { moveNoteToTrash(id); }

    private void moveNoteToTrashFromSwipe(String id) { moveNoteToTrash(id); }

    private void moveNoteToTrash(String id) {
        VaultSession session = app.vaultSession;
        if (session == null || !session.isUnlocked()) { setStatus("The Vault is locked."); return; }
        setStatus("Moving note to Vault Trash…");
        io.execute(() -> {
            String error = null;
            try {
                VaultRepository repository = session.repository();
                repository.moveToTrash(id);
            } catch (Exception e) { error = messageFor(e); }
            final String problem = error;
            main.post(() -> {
                if (disposed || isFinishing() || app.vaultSession != session) return;
                if (problem != null) setStatus(problem); else refreshNotes();
            });
        });
    }

    /** Same left-swipe threshold and slide-to-reveal treatment as the ordinary note cards. */
    private final class VaultSwipeFrame extends FrameLayout {
        private final String noteId;
        private final LinearLayout card;
        private final View background;
        private final int slop;
        private float downX, downY, dx;
        private boolean dragging;
        private VelocityTracker velocity;

        VaultSwipeFrame(String noteId, LinearLayout card) {
            super(activity);
            this.noteId = noteId; this.card = card;
            slop = ViewConfiguration.get(activity).getScaledTouchSlop();
            background = new View(activity) {
                private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
                @Override protected void onDraw(Canvas canvas) {
                    float width = getWidth(), height = getHeight();
                    float left = width + dx + Fx.dp(8);
                    float tileWidth = width - left;
                    if (tileWidth < Fx.dp(6)) return;
                    float armed = Fx.smooth(-dx / width, 0.30f, 0.38f);
                    paint.setStyle(Paint.Style.FILL);
                    paint.setColor(Fx.mix(pal.dark ? 0xFF33120F : 0xFFF1C9C6, pal.dark ? 0xFFB3261E : 0xFFC62828, armed));
                    float radius = Math.min(Fx.dp(28), Math.min(tileWidth, height) / 2f);
                    canvas.drawRoundRect(left, 0, width, height, radius, radius, paint);
                    float fade = Fx.clamp((tileWidth - Fx.dp(48)) / Fx.dp(40), 0f, 1f);
                    if (fade > 0f) {
                        paint.setColor(Fx.alpha(Fx.mix(pal.dark ? 0xFFFFFFFF : 0xFF7A1C16, 0xFFFFFFFF, armed), fade));
                        paint.setTypeface(Fx.semibold); paint.setTextSize(Fx.dp(17f)); paint.setTextAlign(Paint.Align.CENTER);
                        canvas.drawText("Delete", left + tileWidth / 2f, height / 2f + Fx.dp(6f), paint);
                    }
                }
            };
            background.setAlpha(0f);
            addView(background, new LayoutParams(-1, -1));
            addView(card, new LayoutParams(-1, -2));
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            super.onMeasure(widthSpec, heightSpec);
            background.measure(MeasureSpec.makeMeasureSpec(getMeasuredWidth(), MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(card.getMeasuredHeight(), MeasureSpec.EXACTLY));
        }

        @Override public boolean onInterceptTouchEvent(MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = event.getX(); downY = event.getY(); dragging = false; dx = 0f; break;
                case MotionEvent.ACTION_MOVE: {
                    float moveX = event.getX() - downX, moveY = event.getY() - downY;
                    if (!dragging && Math.abs(moveX) > slop && Math.abs(moveX) > Math.abs(moveY) * 1.6f && moveX < 0f) {
                        dragging = true; card.setPressed(false);
                        if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                        velocity = VelocityTracker.obtain();
                        return true;
                    }
                    break;
                }
                default: break;
            }
            return dragging;
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            if (!dragging) return false;
            if (velocity != null) velocity.addMovement(event);
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_MOVE:
                    dx = Math.min(0f, event.getX() - downX);
                    card.setTranslationX(dx); background.setAlpha(1f); background.invalidate();
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    boolean click = event.getActionMasked() == MotionEvent.ACTION_UP
                            && Math.abs(event.getX() - downX) <= slop
                            && Math.abs(event.getY() - downY) <= slop;
                    float speedX = 0f;
                    if (velocity != null) { velocity.computeCurrentVelocity(1000); speedX = velocity.getXVelocity(); velocity.recycle(); velocity = null; }
                    boolean delete = event.getActionMasked() == MotionEvent.ACTION_UP
                            && (dx < -getWidth() * 0.38f || speedX < -1800f);
                    dragging = false;
                    if (delete) {
                // The gesture must not hide/remove the row before encrypted trash commits.
                // ViewPropertyAnimator end actions can be skipped when an animation is cancelled,
                // which previously made a swipe look successful without calling the repository.
                card.animate().cancel();
                card.setTranslationX(0f);
                card.setAlpha(1f);
                dx = 0f;
                background.setAlpha(0f);
                background.invalidate();
                moveNoteToTrashFromSwipe(noteId);
                    } else {
                        Fx.animate(dx, 0f, 420, Fx.SPRING, value -> {
                            dx = value; card.setTranslationX(value); background.invalidate();
                            if (value > -2f) background.setAlpha(0f);
                        }, null);
                        if (click) performClick();
                    }
                    return true;
                }
                default: return true;
            }
        }

        @Override public boolean performClick() {
            super.performClick();
            return true;
        }
    }

    private void confirmDelete(NoteRow row) {
        Sheets.confirm(activity, pal, "Permanently delete this note?",
                "The encrypted record will be removed from Vault storage. Physical flash erasure is not guaranteed.",
                "Delete permanently", true, () -> mutateTrash(row.id, true));
    }

    private void mutateTrash(String id, boolean delete) {
        VaultSession session = app.vaultSession; if (session == null) return;
        setStatus(delete ? "Deleting encrypted record…" : "Restoring note…");
        io.execute(() -> {
            String error = null;
            try { VaultRepository repository=session.repository(); if(delete) repository.permanentlyDelete(id); else repository.restoreFromTrash(id); }
            catch(Exception e){error=messageFor(e);}
            final String problem=error;
            main.post(() -> { if (disposed || isFinishing() || app.vaultSession != session) return; if(problem!=null)setStatus(problem); else refreshNotes(); });
        });
    }

    void lockAfterSave() {
        dismissSheets();
        loaded.clear(); search = null; status = null; body.removeAllViews();
        page = Page.UNLOCK;
        if (header == null) inspectVault(); else { showUnlock(); preflightBiometric(); }
    }

    boolean handleBack() {
        if (page == Page.TRASH) { page=Page.HOME;renderHome();refreshNotes();return true; }
        if (page == Page.HOME) { host.closeVaultScreen(); return true; }
        if (page == Page.SETUP || page == Page.UNLOCK) { host.closeVaultScreen(); return true; }
        return true;
    }

    void destroy() {
        disposed = true;
        dismissSheets();
        loaded.clear();
        clearPasswordFields();
        password = null; confirmation = null; search = null; bioButton = null; status = null;
        header = null;
        body.removeAllViews();
        if (auth != null) auth.close();
        io.shutdown();
        main.removeCallbacksAndMessages(null);
    }

    /** Centered hero used by the loading, create and unlock pages. */
    private void addHeading(String title, String subtitle) {
        Widgets.GlassButton badge = new Widgets.GlassButton(activity, pal, Icons.LOCK, 76); badge.setClickable(false); badge.setActive(true);
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(Fx.dpi(76), Fx.dpi(76)); bl.gravity = Gravity.CENTER_HORIZONTAL; bl.bottomMargin = Fx.dpi(18); body.addView(badge, bl);
        TextView h = text(title, 26, pal.text, Fx.semibold); h.setGravity(Gravity.CENTER); body.addView(h, new LinearLayout.LayoutParams(-1, -2));
        TextView s = text(subtitle, 14.5f, pal.muted, Fx.regular); s.setGravity(Gravity.CENTER); s.setLineSpacing(0, 1.1f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2); lp.topMargin = Fx.dpi(8); lp.bottomMargin = Fx.dpi(24); body.addView(s, lp);
    }

    /** A tinted information box; danger=true uses the warning colour. */
    private void addNotice(String message, boolean danger) {
        TextView t = text(message, 13.5f, danger ? pal.danger : pal.muted, Fx.medium); t.setLineSpacing(0, 1.12f);
        t.setPadding(Fx.dpi(16), Fx.dpi(12), Fx.dpi(16), Fx.dpi(12));
        t.setBackground(danger ? Widgets.round(Fx.alpha(pal.danger, 0.12f), 18) : cardBg(18));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2); lp.topMargin = Fx.dpi(14); body.addView(t, lp);
    }

    private EditText passwordField(String hint) {
        EditText field = new EditText(activity); field.setSingleLine(true); field.setHint(hint); field.setTextColor(pal.text); field.setHintTextColor(pal.muted);
        field.setTextSize(16); field.setTypeface(Fx.medium);
        field.setBackground(Widgets.round(pal.chip, 20)); field.setPadding(Fx.dpi(18), 0, Fx.dpi(18), 0);
        field.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD); field.setTransformationMethod(PasswordTransformationMethod.getInstance());
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(VaultCrypto.MAX_PASSWORD_CHARS)}); return field;
    }

    private View showPasswordRow(EditText field) {
        TextView toggle = text("Show password", 13.5f, pal.accent, Fx.semibold);
        toggle.setPadding(Fx.dpi(8), Fx.dpi(10), Fx.dpi(8), Fx.dpi(10)); toggle.setClickable(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2); lp.gravity = Gravity.END; toggle.setLayoutParams(lp);
        toggle.setOnClickListener(v->{boolean hidden=field.getTransformationMethod()!=null;field.setTransformationMethod(hidden?null:PasswordTransformationMethod.getInstance());toggle.setText(hidden?"Hide password":"Show password");field.setSelection(field.length());});
        return toggle;
    }

    private void addFieldLabel(String value) { TextView t=text(value,13.5f,pal.muted,Fx.medium);LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=Fx.dpi(10);lp.bottomMargin=Fx.dpi(6);lp.leftMargin=Fx.dpi(4);body.addView(t,lp); }
    private LinearLayout.LayoutParams fieldLayout() { return new LinearLayout.LayoutParams(-1,Fx.dpi(56)); }
    private void addSecondary(String label,Runnable click){TextView t=action(label,false);t.setBackground(null);t.setTextColor(pal.muted);LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,Fx.dpi(48));lp.topMargin=Fx.dpi(6);body.addView(t,lp);t.setOnClickListener(v->click.run());}
    private TextView action(String label,boolean primary){TextView t=text(label,16,primary?pal.onAccent:pal.text,Fx.semibold);t.setGravity(Gravity.CENTER);t.setPadding(Fx.dpi(16),0,Fx.dpi(16),0);t.setBackground(Widgets.round(primary?pal.accent:pal.chip,28));t.setClickable(true);Widgets.press(t);return t;}
    private TextView chipButton(String label,int fg,int bg){TextView t=text(label,14.5f,fg,Fx.semibold);t.setGravity(Gravity.CENTER);t.setPadding(Fx.dpi(20),Fx.dpi(10),Fx.dpi(20),Fx.dpi(10));t.setBackground(Widgets.round(bg,20));t.setClickable(true);Widgets.press(t);return t;}
    private TextView text(String value,float size,int color,Typeface face){return Widgets.text(activity,value,size,color,face);}
    private void setStatus(String message){if(status!=null)status.setText(message);}
    private void clearPasswordFields(){if(password!=null)password.setText("");if(confirmation!=null)confirmation.setText("");}
    private static void wipe(char[] chars){if(chars!=null)java.util.Arrays.fill(chars,'\0');}

    private String messageFor(VaultAuthController.Status status){
        switch(status){case INCORRECT_PASSWORD:case AUTHENTICATION_FAILED:return "That password did not unlock the Vault.";case NOT_INITIALIZED:return "The Vault is not set up yet.";case ALREADY_INITIALIZED:return "The Vault has already been initialized.";case BIOMETRIC_CANCELLED:return "Biometric authentication was cancelled. You can use your password.";case BIOMETRIC_LOCKED_OUT:return "Biometrics are temporarily locked. Use your Vault password.";case BIOMETRIC_KEY_INVALIDATED:return "Biometric access needs to be set up again. Your password still works.";case BIOMETRIC_UNAVAILABLE:return "Biometric unlock is unavailable. Use your Vault password.";case HEADER_CORRUPT:return "Vault data could not be read.";case STORAGE_FAILURE:case RESET_INCOMPLETE:return "Vault storage is unavailable. Your changes were not reported as saved.";case INVALID_INPUT:return "Check the entered values and try again.";case UNSUPPORTED_VERSION:return "This Vault format is not supported by this app version.";default:return "Vault authentication could not be completed.";}
    }

    private String messageFor(Exception error){if(error instanceof VaultStorageException){switch(((VaultStorageException)error).kind()){case NOT_INITIALIZED:return "The Vault is not initialized.";case LOCKED:return "The Vault is locked.";case NOTE_NOT_FOUND:return "This Vault note is no longer available.";case RECORD_CORRUPT:case HEADER_CORRUPT:return "Vault data is damaged or could not be authenticated.";case UNSUPPORTED_VERSION:return "This Vault format is not supported.";default:return "Vault storage could not complete this action.";}}return "Vault storage could not complete this action.";}

    private static final class NoteRow {final String id;final Model.Note note;NoteRow(String id,Model.Note note){this.id=id;this.note=note;}}
}
