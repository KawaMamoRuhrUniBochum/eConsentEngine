# Patient lookup: what the integration engine has to do

The eConsent engine sends **one HL7 v2.5 query per search** to an MLLP listener (Mirth Connect "TCP Listener" source, mode *MLLP*, "respond after processing") and reads the answer on the same connection.
It never writes to the KIS. A channel in the integration engine translates the query into whatever the KIS offers (database view, KIS interface, FHIR, web service) and builds the answer.

## Query (from eConsent)

```
MSH|^~\&|ECONSENT|KLINIKUM|MIRTH|KIS|20261220143005||QBP^Q22^QBP_Q21|<id>|P|2.5
QPD|IHE PDQ Query|<id>|@PID.5.1.1^Müller~@PID.5.2^Anna~@PID.7^19800229
RCP|I|20^RD
```

* By name: `@PID.5.1.1` family name, optional `@PID.5.2` given name, `@PID.7` birth date (yyyyMMdd). The channel should match the family name case-insensitively and may allow a prefix match.
* By case number: one criterion `@PV1.19^<Fallnummer>` (the field is configurable: `econsent.patients.hl7.case-number-field`).
* `RCP-2` is the maximum number of answers. Values in the criteria use the standard escapes (`\F\ \S\ \T\ \R\ \E\`).

## Answer (to eConsent)

An `RSP^K22` is expected; the parser reads **every `PID` segment** (and a `PV1` right after it for the case number), so a simple answer works too:

```
MSH|^~\&|MIRTH|KIS|ECONSENT|KLINIKUM|20261220143006||RSP^K22^RSP_K21|<new id>|P|2.5
MSA|AA|<id>
QAK|<id>|OK|IHE PDQ Query|1
QPD|IHE PDQ Query|<id>|...
PID|1||4711^^^KLINIKUM^PI||Müller^Anna||19800229|F|||||||||||<account number>
PV1|1|I|||||||||||||||||V0001
```

| What | Where | Required |
| :--- | :--- | :--- |
| Patient id | PID-3, first component of an identifier (with type code in component 5, e.g. `PI`, if several identifiers are returned) | yes; a PID without it is ignored |
| Family / given name | PID-5.1 / PID-5.2 | yes / recommended |
| Birth date | PID-7 (yyyyMMdd...) | yes, staff use it to confirm the identity |
| Sex | PID-8 | no |
| Case number | PV1-19, else PID-18 | recommended |

**No match:** answer with `QAK-2 = NF` (or no PID at all). **Errors:** `MSA-1 = AE/AR` or an `ERR` segment; the text of `MSA-3`/`ERR-3` is shown to staff, so it must not contain patient data.

## Notes for the channel

* Answer **with the data**, not only with an `ACK`. In Mirth set the source's response to "Destination 1" or build the response in the postprocessor.
* Return at most `RCP-2` patients, and only active/relevant ones; eConsent cuts the list at `econsent.patients.max-results` anyway.
* Restrict the listener to the eConsent server's address and use TLS across networks; the answers contain patient data.
* Use the same character set as `econsent.patients.hl7.charset`.
* This contract was written from the HL7/IHE PDQ standard and tested only against a fake engine. It has not been tried with Orbis, Nexus or iMedOne; adapt the channel, not the application, where a KIS differs.
