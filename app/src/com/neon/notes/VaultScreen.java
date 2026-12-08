package com.neon.notes;

import android.app.Activity;
import android.app.AlertDialog;
import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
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

import java.text.DateFormat;
import java.util.ArrayList;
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
    private Header header;
    private Page page = Page.LOADING;
    private VaultBiometric.Availability bioAvailability;
    private EditText password, confirmation, search;
    private TextView bioButton, status;
    private LinearLayout securityPanel;
    private TextView securityToggle;
    private final List<NoteRow> loaded = new ArrayList<>();
    private volatile boolean disposed;

    VaultScreen(Activity activity, NeonApp app, Palette pal, VaultAuthController auth, Host host) {
        super(activity);
        this.activity = activity; this.app = app; this.pal = pal; this.auth = auth; this.host = host;
        setBackgroundColor(pal.bg);
        setFocusableInTouchMode(true);
        shell = new LinearLayout(activity); shell.setOrientation(LinearLayout.VERTICAL);
        shell.setPadding(Fx.dpi(18), Fx.dpi(8), Fx.dpi(18), Fx.dpi(16));
        addView(shell, new LayoutParams(-1, -1));
        LinearLayout bar = new LinearLayout(activity); bar.setGravity(Gravity.CENTER_VERTICAL);
        TextView back = action("‹", false); back.setContentDescription("Close Vault");
        back.setOnClickListener(v -> host.closeVaultScreen());
        bar.addView(back, new LinearLayout.LayoutParams(Fx.dpi(44), Fx.dpi(44)));
        TextView mark = text("▣", 20, pal.accent, Fx.semibold);
        LinearLayout.LayoutParams ml = new LinearLayout.LayoutParams(Fx.dpi(28), -2); ml.leftMargin = Fx.dpi(6); bar.addView(mark, ml);
        TextView title = text("Vault", 22, pal.text, Fx.semibold);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(0, -2, 1f); tl.leftMargin = Fx.dpi(8); bar.addView(title, tl);
        shell.addView(bar);
        View line = new View(activity); line.setBackgroundColor(pal.divider);
        LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(-1, Fx.dpi(1)); ll.topMargin = Fx.dpi(5); ll.bottomMargin = Fx.dpi(8); shell.addView(line, ll);
        ScrollView scroll = new ScrollView(activity); scroll.setFillViewport(true); scroll.setClipToPadding(false);
        body = new LinearLayout(activity); body.setOrientation(LinearLayout.VERTICAL); body.setPadding(Fx.dpi(3), Fx.dpi(14), Fx.dpi(3), Fx.dpi(24));
        scroll.addView(body, new ScrollView.LayoutParams(-1, -2)); shell.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));
        showLoading("Checking Vault…");
        inspectVault();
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
        body.removeAllViews(); addHeading("Vault", "Your private notes stay encrypted on this device.");
        TextView t = text(message, 15, pal.muted, Fx.regular); body.addView(t);
    }

    private void showSetup() {
        body.removeAllViews(); password = null; confirmation = null;
        addHeading("Create your Vault", "A separate encrypted space for notes you want to keep private.");
        addFieldLabel("Vault password");
        password = passwordField("Enter a password"); body.addView(password, fieldLayout());
        body.addView(showPasswordRow(password));
        addFieldLabel("Confirm password");
        confirmation = passwordField("Enter it again"); body.addView(confirmation, fieldLayout());
        body.addView(showPasswordRow(confirmation));
        TextView rules = text("Use 1–1024 characters. Passwords are normalized by the Vault cryptography. The two entries must match exactly.", 13, pal.muted, Fx.regular);
        LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(-1, -2); rl.topMargin = Fx.dpi(12); body.addView(rules, rl);
        TextView warning = text("If you forget this password, existing Vault notes cannot be recovered.", 13, pal.danger, Fx.medium);
        LinearLayout.LayoutParams wl = new LinearLayout.LayoutParams(-1, -2); wl.topMargin = Fx.dpi(12); body.addView(warning, wl);
        status = text("", 13, pal.danger, Fx.medium); LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-1, -2); sl.topMargin = Fx.dpi(8); body.addView(status, sl);
        TextView create = action("Create Vault", true); LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(-1, Fx.dpi(52)); cl.topMargin = Fx.dpi(18); body.addView(create, cl);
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
        body.removeAllViews(); password = null;
        addHeading("Unlock your Vault", "Your encrypted notes are available after authentication.");
        addFieldLabel("Vault password");
        password = passwordField("Enter your Vault password"); body.addView(password, fieldLayout()); body.addView(showPasswordRow(password));
        status = text("", 13, pal.danger, Fx.medium); LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-1, -2); sl.topMargin = Fx.dpi(8); body.addView(status, sl);
        TextView unlock = action("Unlock", true); LinearLayout.LayoutParams ul = new LinearLayout.LayoutParams(-1, Fx.dpi(52)); ul.topMargin = Fx.dpi(14); body.addView(unlock, ul);
        unlock.setOnClickListener(v -> unlockPassword());
        bioButton = action("Unlock with biometrics", false); bioButton.setVisibility(GONE);
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-1, Fx.dpi(50)); bl.topMargin = Fx.dpi(8); body.addView(bioButton, bl);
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
        body.removeAllViews(); addHeading("Vault notes", "Encrypted notes stored separately from your regular notes.");
        LinearLayout actions = new LinearLayout(activity); actions.setOrientation(LinearLayout.HORIZONTAL);
        TextView create = action("＋  New note", true); actions.addView(create, new LinearLayout.LayoutParams(0, Fx.dpi(48), 1f));
        LinearLayout.LayoutParams spacer = new LinearLayout.LayoutParams(Fx.dpi(8), 1); actions.addView(new View(activity), spacer);
        TextView trash = action("Trash", false); actions.addView(trash, new LinearLayout.LayoutParams(Fx.dpi(92), Fx.dpi(48)));
        body.addView(actions); create.setOnClickListener(v -> { Model.Note note = new Model.Note(); note.category = "Vault"; host.openVaultEditor(note, null, true); });
        trash.setOnClickListener(v -> { page = Page.TRASH; renderTrash(); refreshNotes(); });
        TextView lock = action("Lock Vault", false); LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(-1, Fx.dpi(46)); ll.topMargin = Fx.dpi(9); body.addView(lock, ll);
        lock.setOnClickListener(v -> host.lockVaultSession());
        securityToggle = action("Vault security", false); LinearLayout.LayoutParams sec = new LinearLayout.LayoutParams(-1, Fx.dpi(44)); sec.topMargin = Fx.dpi(6); body.addView(securityToggle, sec);
        securityPanel = new LinearLayout(activity); securityPanel.setOrientation(LinearLayout.VERTICAL); securityPanel.setVisibility(GONE); body.addView(securityPanel);
        securityToggle.setOnClickListener(v -> { securityPanel.setVisibility(securityPanel.getVisibility()==VISIBLE?GONE:VISIBLE); updateSecurityOptions(); });
        search = new EditText(activity); search.setSingleLine(true); search.setHint("Search titles on this device"); search.setTextColor(pal.text); search.setHintTextColor(pal.muted); search.setBackground(Widgets.round(pal.card, 18)); search.setPadding(Fx.dpi(15), 0, Fx.dpi(15), 0);
        LinearLayout.LayoutParams ql = new LinearLayout.LayoutParams(-1, Fx.dpi(48)); ql.topMargin = Fx.dpi(15); body.addView(search, ql);
        search.addTextChangedListener(new TextWatcher() { @Override public void beforeTextChanged(CharSequence s,int a,int c,int f){} @Override public void onTextChanged(CharSequence s,int a,int before,int count){ renderRows(); } @Override public void afterTextChanged(Editable e){} });
        TextView privateHint = text("Titles are decrypted only while the Vault is unlocked; no plaintext index is saved.", 12, pal.muted, Fx.regular); LinearLayout.LayoutParams hl = new LinearLayout.LayoutParams(-1,-2); hl.topMargin=Fx.dpi(8);body.addView(privateHint,hl);
        status = text("Loading notes…", 13, pal.muted, Fx.regular); LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-1,-2);sl.topMargin=Fx.dpi(12);body.addView(status,sl);
        rows = new LinearLayout(activity); rows.setOrientation(LinearLayout.VERTICAL); LinearLayout.LayoutParams rl=new LinearLayout.LayoutParams(-1,-2);rl.topMargin=Fx.dpi(8);body.addView(rows,rl);
    }

    private LinearLayout rows;

    private void renderTrash() {
        body.removeAllViews(); addHeading("Vault trash", "Restore a note or permanently remove its encrypted record.");
        TextView permanentNote = text("Permanent deletion removes the encrypted record from app storage. Flash storage may retain physical remnants.", 13, pal.danger, Fx.medium); body.addView(permanentNote);
        TextView back = action("‹  Vault notes", false); LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-1,Fx.dpi(46));bl.topMargin=Fx.dpi(12);body.addView(back,bl);
        back.setOnClickListener(v -> { page=Page.HOME;renderHome();refreshNotes(); });
        status = text("Loading trash…",13,pal.muted,Fx.regular);LinearLayout.LayoutParams sl=new LinearLayout.LayoutParams(-1,-2);sl.topMargin=Fx.dpi(10);body.addView(status,sl);
        rows = new LinearLayout(activity); rows.setOrientation(LinearLayout.VERTICAL); LinearLayout.LayoutParams rl=new LinearLayout.LayoutParams(-1,-2);rl.topMargin=Fx.dpi(8);body.addView(rows,rl);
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
        if(securityPanel==null)return;
        securityPanel.removeAllViews();
        if(header==null){securityPanel.addView(text("Loading Vault security settings…",13,pal.muted,Fx.regular));return;}
        addSecurityAction("Change Vault password",()->changePasswordDialog());
        boolean enabled=header.hasBiometric();
        addSecurityAction(enabled?"Turn off biometric unlock":"Set up biometric unlock",()->{
            if(enabled)new AlertDialog.Builder(activity).setTitle("Turn off biometric unlock?")
                    .setMessage("Password access will remain available.")
                    .setNegativeButton("Cancel",(d,w)->d.dismiss())
                    .setPositiveButton("Continue",(d,w)->reauthPassword(enabled)).show();
            else reauthPassword(enabled);
        });
    }

    private void addSecurityAction(String label,Runnable action){TextView t=action(label,false);LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,Fx.dpi(42));lp.topMargin=Fx.dpi(5);securityPanel.addView(t,lp);t.setOnClickListener(v->action.run());}

    private void reauthPassword(boolean disable) {
        EditText field=passwordField("Vault password");
        LinearLayout box=new LinearLayout(activity);box.setOrientation(LinearLayout.VERTICAL);box.setPadding(Fx.dpi(18),Fx.dpi(8),Fx.dpi(18),Fx.dpi(4));box.addView(field,fieldLayout());
        AlertDialog dialog=new AlertDialog.Builder(activity).setTitle(disable?"Confirm password":"Verify your Vault password")
                .setView(box).setNegativeButton("Cancel",(d,w)->d.dismiss()).setPositiveButton("Continue",null).create();
        dialog.setOnShowListener(v->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(btn->{
            char[] secret=field.getText().toString().toCharArray();
            if(secret.length==0||secret.length>VaultCrypto.MAX_PASSWORD_CHARS){wipe(secret);toast("Enter your Vault password.");return;}
            dialog.dismiss();
            if(disable) disableBiometrics(secret); else enrollBiometrics(secret);
            wipe(secret);
        }));dialog.show();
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
        EditText old=passwordField("Current Vault password"), next=passwordField("New Vault password"), confirm=passwordField("Confirm new password");
        LinearLayout box=new LinearLayout(activity);box.setOrientation(LinearLayout.VERTICAL);box.setPadding(Fx.dpi(18),Fx.dpi(8),Fx.dpi(18),Fx.dpi(4));
        box.addView(old,fieldLayout());box.addView(next,fieldLayout());box.addView(confirm,fieldLayout());
        AlertDialog dialog=new AlertDialog.Builder(activity).setTitle("Change Vault password").setView(box)
                .setNegativeButton("Cancel",(d,w)->d.dismiss()).setPositiveButton("Change",null).create();
        dialog.setOnShowListener(v->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(btn->{
            char[] a=old.getText().toString().toCharArray(),b=next.getText().toString().toCharArray(),c=confirm.getText().toString().toCharArray();
            if(b.length==0||b.length>VaultCrypto.MAX_PASSWORD_CHARS){toast("Use 1–"+VaultCrypto.MAX_PASSWORD_CHARS+" characters for the new password.");wipe(a);wipe(b);wipe(c);return;}
            if(!java.util.Arrays.equals(b,c)){toast("The new passwords do not match.");wipe(a);wipe(b);wipe(c);return;}
            dialog.dismiss();auth.changePassword(a,b,c,VaultCrypto.DEFAULT_ITERATIONS,result->{toast(result.isSuccess()?"Vault password changed.":messageFor(result.status()));});wipe(a);wipe(b);wipe(c);
        }));dialog.show();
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
                loaded.clear(); loaded.addAll(result);
                if (problem != null) setStatus(problem); else renderRows();
            });
        });
    }

    private void renderRows() {
        if (rows == null) return;
        rows.removeAllViews();
        String query = search == null ? "" : search.getText().toString().trim().toLowerCase(Locale.ROOT);
        int count = 0;
        for (NoteRow row : loaded) {
            String title = row.note.title(); if (title.isEmpty()) title = "Untitled note";
            if (!title.toLowerCase(Locale.ROOT).contains(query)) continue;
            count++;
            LinearLayout card = new LinearLayout(activity); card.setOrientation(LinearLayout.VERTICAL); card.setPadding(Fx.dpi(15),Fx.dpi(12),Fx.dpi(12),Fx.dpi(11)); card.setBackground(Widgets.round(pal.card,18));
            TextView titleView = text(title,16,pal.text,Fx.semibold); card.addView(titleView);
            TextView meta = text(DateFormat.getDateInstance(DateFormat.MEDIUM, Locale.getDefault()).format(new Date(row.note.modified)),12,pal.muted,Fx.regular);LinearLayout.LayoutParams ml=new LinearLayout.LayoutParams(-1,-2);ml.topMargin=Fx.dpi(3);card.addView(meta,ml);
            LinearLayout.LayoutParams cl=new LinearLayout.LayoutParams(-1,-2);cl.bottomMargin=Fx.dpi(8);
            if (page == Page.HOME) {
                LinearLayout controls = new LinearLayout(activity); controls.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
                TextView moveToTrash = action("Move to Trash", false); controls.addView(moveToTrash); card.addView(controls);
                moveToTrash.setOnClickListener(v -> moveNoteToTrashFromButton(row.id));
                card.setOnClickListener(v -> host.openVaultEditor(row.note, row.id, false));
                rows.addView(new VaultSwipeFrame(row.id, card), cl);
            } else {
                rows.addView(card, cl);
                LinearLayout controls = new LinearLayout(activity); controls.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
                TextView restore = action("Restore", false); TextView delete = action("Delete", false);
                controls.addView(restore); controls.addView(delete); card.addView(controls);
                restore.setOnClickListener(v -> mutateTrash(row.id, false));
                delete.setOnClickListener(v -> confirmDelete(row));
            }
        }
        if (count == 0 && status != null) status.setText(page == Page.HOME ? "No Vault notes yet." : "Vault trash is empty.");
        else if (status != null) status.setText("");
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
        new AlertDialog.Builder(activity).setTitle("Permanently delete this note?")
                .setMessage("The encrypted record will be removed from Vault storage. Physical flash erasure is not guaranteed.")
                .setNegativeButton("Cancel", (d,w) -> d.dismiss())
                .setPositiveButton("Delete permanently", (d,w) -> mutateTrash(row.id, true)).show();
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
        loaded.clear();
        clearPasswordFields();
        password = null; confirmation = null; search = null; bioButton = null; status = null;
        header = null;
        body.removeAllViews();
        if (auth != null) auth.close();
        io.shutdown();
        main.removeCallbacksAndMessages(null);
    }

    private void addHeading(String title, String subtitle) {
        TextView h = text(title, 25, pal.text, Fx.semibold); body.addView(h);
        TextView s = text(subtitle, 14, pal.muted, Fx.regular); LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=Fx.dpi(5);lp.bottomMargin=Fx.dpi(18);body.addView(s,lp);
    }

    private EditText passwordField(String hint) {
        EditText field = new EditText(activity); field.setSingleLine(true); field.setHint(hint); field.setTextColor(pal.text); field.setHintTextColor(pal.muted);
        field.setBackground(Widgets.round(pal.card,16)); field.setPadding(Fx.dpi(14),0,Fx.dpi(14),0);
        field.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD); field.setTransformationMethod(PasswordTransformationMethod.getInstance());
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(VaultCrypto.MAX_PASSWORD_CHARS)}); return field;
    }

    private View showPasswordRow(EditText field) {
        TextView toggle=action("Show password",false); LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-2,Fx.dpi(38));lp.gravity=Gravity.END; toggle.setOnClickListener(v->{boolean hidden=field.getTransformationMethod()!=null;field.setTransformationMethod(hidden?null:PasswordTransformationMethod.getInstance());toggle.setText(hidden?"Hide password":"Show password");field.setSelection(field.length());});return toggle;
    }

    private void addFieldLabel(String value) { TextView t=text(value,13,pal.muted,Fx.medium);LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=Fx.dpi(8);lp.bottomMargin=Fx.dpi(5);body.addView(t,lp); }
    private LinearLayout.LayoutParams fieldLayout() { LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,Fx.dpi(52));lp.bottomMargin=Fx.dpi(1);return lp; }
    private void addSecondary(String label,Runnable click){TextView t=action(label,false);LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,Fx.dpi(46));lp.topMargin=Fx.dpi(6);body.addView(t,lp);t.setOnClickListener(v->click.run());}
    private TextView action(String label,boolean primary){TextView t=text(label,15,primary?pal.onAccent:pal.text,Fx.semibold);t.setGravity(Gravity.CENTER);t.setPadding(Fx.dpi(12),0,Fx.dpi(12),0);t.setBackground(Widgets.round(primary?pal.accent:pal.card,18));t.setClickable(true);Widgets.press(t);return t;}
    private TextView text(String value,float size,int color,Typeface face){TextView t=new TextView(activity);t.setText(value);t.setTextSize(size);t.setTextColor(color);t.setTypeface(face);return t;}
    private void setStatus(String message){if(status!=null)status.setText(message);}
    private void clearPasswordFields(){if(password!=null)password.setText("");if(confirmation!=null)confirmation.setText("");}
    private static void wipe(char[] chars){if(chars!=null)java.util.Arrays.fill(chars,'\0');}

    private String messageFor(VaultAuthController.Status status){
        switch(status){case INCORRECT_PASSWORD:case AUTHENTICATION_FAILED:return "That password did not unlock the Vault.";case NOT_INITIALIZED:return "The Vault is not set up yet.";case ALREADY_INITIALIZED:return "The Vault has already been initialized.";case BIOMETRIC_CANCELLED:return "Biometric authentication was cancelled. You can use your password.";case BIOMETRIC_LOCKED_OUT:return "Biometrics are temporarily locked. Use your Vault password.";case BIOMETRIC_KEY_INVALIDATED:return "Biometric access needs to be set up again. Your password still works.";case BIOMETRIC_UNAVAILABLE:return "Biometric unlock is unavailable. Use your Vault password.";case HEADER_CORRUPT:return "Vault data could not be read.";case STORAGE_FAILURE:case RESET_INCOMPLETE:return "Vault storage is unavailable. Your changes were not reported as saved.";case INVALID_INPUT:return "Check the entered values and try again.";case UNSUPPORTED_VERSION:return "This Vault format is not supported by this app version.";default:return "Vault authentication could not be completed.";}
    }

    private String messageFor(Exception error){if(error instanceof VaultStorageException){switch(((VaultStorageException)error).kind()){case NOT_INITIALIZED:return "The Vault is not initialized.";case LOCKED:return "The Vault is locked.";case NOTE_NOT_FOUND:return "This Vault note is no longer available.";case RECORD_CORRUPT:case HEADER_CORRUPT:return "Vault data is damaged or could not be authenticated.";case UNSUPPORTED_VERSION:return "This Vault format is not supported.";default:return "Vault storage could not complete this action.";}}return "Vault storage could not complete this action.";}

    private static final class NoteRow {final String id;final Model.Note note;NoteRow(String id,Model.Note note){this.id=id;this.note=note;}}
}
