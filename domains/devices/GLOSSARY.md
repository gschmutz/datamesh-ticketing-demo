# Device Management

The vocabulary of the domain that knows the equipment people use and how it is doing. It draws on a device management **Legacy System**.

## Language

**Device**:
A piece of equipment that people use and that the device management system keeps track of, such as a printer: what kind it is, its model, where it stands and what condition it is in. A printer is shared by many people and belongs to a place, not to a person.
_Avoid_: Asset, configuration item, CI, equipment

**Print Job**:
One document that a person sent to a printer, with the outcome (printed or failed); it shows who used which **Device** when and whether it worked. It records who and when, never what was printed.
_Avoid_: Job, print request
