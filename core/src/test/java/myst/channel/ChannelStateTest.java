package myst.channel;

import static org.junit.Assert.*;

import java.util.Arrays;
import java.util.List;
import myst.crypto.*;
import org.junit.Test;

public class ChannelStateTest {
    private final MystIdentity owner = MystIdentity.generate(), alice = MystIdentity.generate(), bob = MystIdentity.generate(), mallory = MystIdentity.generate();

    private ChannelState setup(ChannelState[] members) {
        ChannelState o = ChannelState.create("crew", owner);
        for (int i = 0; i < members.length; i++) {
            MystIdentity me = i == 0 ? alice : bob;
            members[i] = ChannelState.join(ChannelInvite.decode(o.invite()), me);
            assertNotNull(o.onJoinFrame(owner, members[i].joinRequest(me, "m" + i)));
            assertTrue(o.approve(MystIdentity.fingerprintOf(me.publicKey())));
        }
        return o;
    }

    @Test public void inviteCarriesOwnerAndOldInvitesStillWork() {
        ChannelState o = ChannelState.create("crew", owner);
        ChannelInvite inv = ChannelInvite.decode(o.invite());
        assertArrayEquals(owner.publicKey(), inv.ownerPub);
        assertTrue(Arrays.equals(o.key(), inv.key));
        ChannelInvite old = ChannelInvite.decode(ChannelInvite.encode("x", ChannelCrypto.generateKey()));
        assertNull(old.ownerPub);
        assertNull(ChannelInvite.decode(o.invite() + "A"));           // damaged owner part
    }

    @Test public void ownerSeesJoinRequestsAndMustApprove() {
        ChannelState o = ChannelState.create("crew", owner);
        ChannelState a = ChannelState.join(ChannelInvite.decode(o.invite()), alice);
        ChannelState.Member req = o.onJoinFrame(owner, a.joinRequest(alice, "Alice"));
        assertEquals("Alice", req.label);
        assertEquals(1, o.joinRequests().size());
        assertEquals(0, o.members().size());                          // not a member until approved
        assertTrue(o.approve(req.fingerprint()));
        assertEquals(1, o.members().size());
        assertNull("repeat request from a member is ignored", o.onJoinFrame(owner, a.joinRequest(alice, "Alice")));
    }

    @Test public void joinRequestForSomeoneElseOrTamperedIsIgnored() {
        ChannelState o = ChannelState.create("crew", owner);
        ChannelState a = ChannelState.join(ChannelInvite.decode(o.invite()), alice);
        byte[] f = a.joinRequest(alice, "A");
        assertNull(o.onJoinFrame(bob, f));                            // wrong recipient
        for (int i = 0; i < f.length; i++) { byte[] t = f.clone(); t[i] ^= 1; assertNull("byte " + i, o.onJoinFrame(owner, t)); }
    }

    @Test public void removingAMemberRotatesTheKeyAndOnlyRemainingMembersGetIt() {
        ChannelState[] m = new ChannelState[2];
        ChannelState o = setup(m);
        byte[] oldKey = o.key();
        List<ChannelState.Outgoing> drops = o.remove(owner, MystIdentity.fingerprintOf(bob.publicKey()));
        assertEquals(1, drops.size());
        assertFalse("owner switched keys", Arrays.equals(oldKey, o.key()));
        assertEquals(1, o.epoch());
        // Alice installs it and acks
        byte[] ack = m[0].onRekeyFrame(alice, drops.get(0).frame);
        assertNotNull(ack);
        assertArrayEquals(o.key(), m[0].key());
        assertEquals(1, m[0].epoch());
        assertTrue(o.onAckFrame(owner, ack));
        assertTrue("nothing pending after ack", o.pendingDrops().isEmpty());
        // Bob never got a drop, still has the old key, can't open Alice's frame, and can't use the owner's frame either
        assertArrayEquals(oldKey, m[1].key());
        assertNull(m[1].onRekeyFrame(bob, drops.get(0).frame));
        assertNull(KeyDrop.open(bob, drops.get(0).frame));
        // and a message under the new key is unreadable with Bob's old key
        byte[] sealed = new ChannelCrypto(o.key()).sealText("secret".getBytes());
        assertNull(new ChannelCrypto(m[1].key()).openText(sealed));
        // Bob is banned: asking to rejoin is ignored
        assertNull(o.onJoinFrame(owner, m[1].joinRequest(bob, "Bob")));
    }

    @Test public void rekeyFromAnyoneButTheOwnerIsRejected() {
        ChannelState[] m = new ChannelState[1];
        ChannelState o = setup(m);
        // Mallory pretends to be the owner and sends Alice a key
        ChannelState fake = ChannelState.create("crew", mallory);
        fake.onJoinFrame(mallory, ChannelState.join(ChannelInvite.decode(fake.invite()), alice).joinRequest(alice, "a"));
        fake.approve(MystIdentity.fingerprintOf(alice.publicKey()));
        // build a removal on the fake channel so it produces a drop addressed to Alice
        fake.onJoinFrame(mallory, ChannelState.join(ChannelInvite.decode(fake.invite()), bob).joinRequest(bob, "b"));
        fake.approve(MystIdentity.fingerprintOf(bob.publicKey()));
        List<ChannelState.Outgoing> drops = fake.remove(mallory, MystIdentity.fingerprintOf(bob.publicKey()));
        byte[] before = m[0].key();
        assertNull(m[0].onRekeyFrame(alice, drops.get(0).frame));
        assertArrayEquals(before, m[0].key());
    }

    @Test public void oldKeyDropCannotBeReplayedAfterANewerOne() {
        ChannelState[] m = new ChannelState[2];
        ChannelState o = setup(m);
        List<ChannelState.Outgoing> d1 = o.remove(owner, MystIdentity.fingerprintOf(bob.publicKey()));
        assertNotNull(m[0].onRekeyFrame(alice, d1.get(0).frame));
        assertNull("same drop twice", m[0].onRekeyFrame(alice, d1.get(0).frame));
        // second removal (bob removed already, add carol-like via mallory)
        o.onJoinFrame(owner, ChannelState.join(ChannelInvite.decode(o.invite()), mallory).joinRequest(mallory, "M"));
        o.approve(MystIdentity.fingerprintOf(mallory.publicKey()));
        List<ChannelState.Outgoing> d2 = o.remove(owner, MystIdentity.fingerprintOf(mallory.publicKey()));
        assertNotNull(m[0].onRekeyFrame(alice, d2.get(0).frame));
        assertEquals(2, m[0].epoch());
        assertNull("stale epoch-1 drop replayed", m[0].onRekeyFrame(alice, d1.get(0).frame));
        assertArrayEquals(o.key(), m[0].key());
    }

    @Test public void tamperedKeyDropChangesNothing() {
        ChannelState[] m = new ChannelState[2];
        ChannelState o = setup(m);
        byte[] f = o.remove(owner, MystIdentity.fingerprintOf(bob.publicKey())).get(0).frame;
        byte[] before = m[0].key();
        for (int i = 0; i < f.length; i++) { byte[] t = f.clone(); t[i] ^= 1; assertNull("byte " + i, m[0].onRekeyFrame(alice, t)); }
        assertArrayEquals(before, m[0].key());
        assertEquals(0, m[0].epoch());
    }

    @Test public void unackedDropsSurviveARestartAndAreStillValid() {
        ChannelState[] m = new ChannelState[2];
        ChannelState o = setup(m);
        o.remove(owner, MystIdentity.fingerprintOf(bob.publicKey()));
        ChannelState again = ChannelState.deserialize(o.serialize());
        assertNotNull(again);
        assertEquals(1, again.pendingDrops().size());
        assertNotNull(m[0].onRekeyFrame(alice, again.pendingDrops().get(0).frame));
        assertArrayEquals(again.key(), m[0].key());
    }

    @Test public void persistenceRoundTripAndDamageDetection() {
        ChannelState[] m = new ChannelState[2];
        ChannelState o = setup(m);
        byte[] data = o.serialize();
        ChannelState r = ChannelState.deserialize(data);
        assertArrayEquals(o.key(), r.key());
        assertEquals(2, r.members().size());
        assertTrue(r.isOwner());
        assertEquals("crew", r.name());
        ChannelState mem = ChannelState.deserialize(m[0].serialize());
        assertFalse(mem.isOwner());
        assertArrayEquals(owner.publicKey(), mem.ownerPub());
        assertNull(ChannelState.deserialize(Arrays.copyOf(data, data.length - 1)));
        byte[] extra = Arrays.copyOf(data, data.length + 1);
        assertNull(ChannelState.deserialize(extra));
        assertNull(ChannelState.deserialize(new byte[0]));
        byte[] v = data.clone(); v[0] = 9; assertNull(ChannelState.deserialize(v));
    }

    @Test public void destroyZeroesKeyAndOldInviteHasNoOwnerSoCannotRotate() {
        ChannelState o = ChannelState.create("c", owner);
        o.destroy();
        assertEquals(0, o.members().size());
        ChannelState legacy = ChannelState.join(ChannelInvite.decode(ChannelInvite.encode("x", ChannelCrypto.generateKey())), alice);
        assertFalse(legacy.canRotate());
        assertNull(legacy.joinRequest(alice, "a"));
    }

    @Test(expected = IllegalStateException.class) public void membersCannotRemoveAnyone() {
        ChannelState[] m = new ChannelState[1]; setup(m);
        m[0].remove(alice, "x");
    }

    @Test public void receiptsRoundTripAndRejectWrongKeyOrTamper() {
        ChannelCrypto c = new ChannelCrypto(ChannelCrypto.generateKey());
        byte[] ref = {1, 2, 3, 4, 5, 6, 7, 8};
        byte[] s = Receipt.seal(c, Receipt.READ, ref, 12345);
        Receipt r = Receipt.open(c, s);
        assertEquals(Receipt.READ, r.kind); assertEquals("0102030405060708", r.refId); assertEquals(12345, r.atMs);
        assertNull(Receipt.open(new ChannelCrypto(ChannelCrypto.generateKey()), s));
        for (int i = 0; i < s.length; i++) { byte[] t = s.clone(); t[i] ^= 1; assertNull("byte " + i, Receipt.open(c, t)); }
    }
}
