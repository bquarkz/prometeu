package p.studio.ui.javafx.code

import p.studio.api.session.SemanticRenameIdentification
import p.studio.api.session.SemanticRenameStatus
import spock.lang.Specification
import spock.lang.Unroll

class RenameSelectionSpec extends Specification {
	@Unroll
	def 'selection #anchor to #caret is accepted: #accepted'() {
		given:
		def identification = new SemanticRenameIdentification(SemanticRenameStatus.READY, '', [], 4, 8)

		expect:
		CodeDocuments.renameSelectionMatches(anchor, caret, identification) == accepted

		where:
		anchor | caret || accepted
		4      | 4 || true
		4      | 8 || true
		8      | 4 || true
		4      | 6 || false
		4      | 12 || false
		0      | 8 || false
	}
}
