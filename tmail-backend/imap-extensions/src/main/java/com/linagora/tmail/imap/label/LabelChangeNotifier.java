/********************************************************************
 *  As a subpart of Twake Mail, this file is edited by Linagora.    *
 *                                                                  *
 *  https://twake-mail.com/                                         *
 *  https://linagora.com                                            *
 *                                                                  *
 *  This file is subject to The Affero Gnu Public License           *
 *  version 3.                                                      *
 *                                                                  *
 *  https://www.gnu.org/licenses/agpl-3.0.en.html                   *
 *                                                                  *
 *  This program is distributed in the hope that it will be         *
 *  useful, but WITHOUT ANY WARRANTY; without even the implied      *
 *  warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR         *
 *  PURPOSE. See the GNU Affero General Public License for          *
 *  more details.                                                   *
 ********************************************************************/

package com.linagora.tmail.imap.label;

import jakarta.inject.Named;

import org.apache.james.core.Username;
import org.apache.james.events.Event;
import org.apache.james.events.EventBus;
import org.apache.james.jmap.InjectionKeys;
import org.apache.james.jmap.api.change.State;
import org.apache.james.jmap.api.model.AccountId;
import org.apache.james.jmap.api.model.TypeName;
import org.apache.james.jmap.change.AccountIdRegistrationKey;
import org.apache.james.jmap.change.StateChangeEvent;
import org.apache.james.jmap.core.UuidState;

import com.google.inject.Inject;
import com.linagora.tmail.james.jmap.label.LabelChangeRepository;
import com.linagora.tmail.james.jmap.label.LabelTypeName$;
import com.linagora.tmail.james.jmap.model.LabelChange;
import com.linagora.tmail.james.jmap.model.LabelId;

import reactor.core.publisher.Mono;

/**
 * Records the label changes and notifies JMAP clients of them, as the JMAP {@code Label/set} method does
 * (LabelChangesPopulate): JMAP clients then see the labels created or deleted over IMAP through {@code Label/changes} and push.
 */
public class LabelChangeNotifier {
    private static final scala.collection.immutable.Set<LabelId> NONE = scala.collection.immutable.Set$.MODULE$.empty();

    private final EventBus jmapEventBus;
    private final LabelChangeRepository labelChangeRepository;
    private final State.Factory stateFactory;

    @Inject
    public LabelChangeNotifier(@Named(InjectionKeys.JMAP) EventBus jmapEventBus, LabelChangeRepository labelChangeRepository,
                               State.Factory stateFactory) {
        this.jmapEventBus = jmapEventBus;
        this.labelChangeRepository = labelChangeRepository;
        this.stateFactory = stateFactory;
    }

    public Mono<Void> created(Username username, LabelId labelId) {
        return notify(username, NONE.incl(labelId), NONE);
    }

    public Mono<Void> destroyed(Username username, LabelId labelId) {
        return notify(username, NONE, NONE.incl(labelId));
    }

    // Deferred: the state is generated once the label write completed, so it sorts after it.
    private Mono<Void> notify(Username username, scala.collection.immutable.Set<LabelId> created, scala.collection.immutable.Set<LabelId> destroyed) {
        return Mono.defer(() -> saveAndDispatch(username, created, destroyed));
    }

    private Mono<Void> saveAndDispatch(Username username, scala.collection.immutable.Set<LabelId> created, scala.collection.immutable.Set<LabelId> destroyed) {
        State state = stateFactory.generate();
        LabelChange change = new LabelChange(AccountId.fromUsername(username), created, NONE, destroyed, state);
        scala.collection.immutable.Map<TypeName, org.apache.james.jmap.api.model.State> changes = scala.collection.immutable.Map$.MODULE$
            .<TypeName, org.apache.james.jmap.api.model.State>empty()
            .updated(LabelTypeName$.MODULE$, UuidState.fromJava(state));

        return Mono.from(labelChangeRepository.save(change))
            .then(Mono.from(jmapEventBus.dispatch(new StateChangeEvent(Event.EventId.random(), username, changes),
                AccountIdRegistrationKey.of(username))));
    }
}
