package com.goreecloud.ai.preview;

import android.content.Context;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import static org.junit.Assert.*;

/** Disposable installation only; no existing user database may be touched. */
public final class PersonalConversationRuntimeTest {
    @Test public void explicitHistoryPersistsAndStaysScoped() {
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertFalse("Requires a fresh disposable installation",context.getDatabasePath(PersonalConversationStore.DATABASE).exists());
        long a,b;
        try(PersonalConversationStore store=new PersonalConversationStore(context)) {
            a=store.create("Synthetic A"); b=store.create("Synthetic B");
            assertEquals(0,store.turns(a,0).size());
            store.appendCompleted(a,0,"First A","Reply A");
            LocalTurnSession session=new LocalTurnSession();
            session.start("First B",new LocalTurnSession.ProviderCall() {
                @Override public void start(String prompt,LocalTurnSession.Listener listener) {
                    listener.onText("Reply B"); listener.onComplete();
                }
                @Override public void requestStop() {}
            });
            CompletedTurnSave gate=new CompletedTurnSave(session,store::appendCompleted);
            CompletedTurnSave.Review review=gate.prepare(b,0);
            assertEquals(0,store.turns(b,0).size());
            gate.confirm(review);
            assertThrows(IllegalStateException.class,()->gate.confirm(review));
            assertEquals(1,store.turns(b,1).size());
            assertThrows(IllegalArgumentException.class,()->store.appendCompleted(a,0,"Stale","Rejected"));
            assertThrows(IllegalArgumentException.class,()->store.turns(a,0));
            assertThrows(IllegalArgumentException.class,()->store.appendCompleted(a,1," ","Rejected"));
            assertEquals(1,store.read(a).revision);
            store.rename(a,1,"Renamed A");
            assertThrows(IllegalArgumentException.class,()->store.remove(a,1));
            assertEquals(2,store.read(a).revision);
        }
        try(PersonalConversationStore store=new PersonalConversationStore(context)) {
            assertEquals(2,store.conversations().size());
            assertEquals("Renamed A",store.read(a).title);
            assertEquals("Reply A",store.turns(a,2).get(0).reply);
            assertEquals("Reply B",store.turns(b,1).get(0).reply);
            for(int i=1;i<PersonalConversationStore.MAX_TURNS;i++)
                store.appendCompleted(a,1+i,"Synthetic prompt "+i,"Synthetic reply "+i);
            long rev=store.read(a).revision;
            assertEquals(64,store.turns(a,rev).size());
            assertThrows(IllegalArgumentException.class,()->store.appendCompleted(a,rev,"Overflow","Rejected"));
            assertEquals(rev,store.read(a).revision);
            store.remove(a,rev);
            assertThrows(IllegalArgumentException.class,()->store.read(a));
            assertThrows(IllegalArgumentException.class,()->store.turns(a,rev));
            assertEquals("Reply B",store.turns(b,1).get(0).reply);
            assertEquals(1,store.conversations().size());
        }
    }
}
