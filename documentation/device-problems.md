# Creating problems on devices

To show how the ticket advisor reacts to a faulty printer, you need a printer that has a problem. The legacy print management system has no UI for that, so the demo has a simulator that does what the print server and the device discovery would do: it writes print jobs and changes a device's status, error code and toner level.

The simulator is [`legacy-systems/printmgmt/simulator/simulate.py`](../legacy-systems/printmgmt/simulator/simulate.py). It needs only Python 3 and Docker. It writes into the legacy schema `pm` of the database `devices` through `docker exec postgresql`, so the stack must be running (`./deploy.sh`). Nothing runs it automatically.

## Cause one specific problem

```sh
cd legacy-systems/printmgmt/simulator

./simulate.py jam         --printer PRT-2F-01 --user frank   # paper jam, frank's job fails
./simulate.py toner-low   --printer PRT-1F-01                # toner drops to 8 percent
./simulate.py toner-empty --printer PRT-1F-01
./simulate.py cover-open  --printer PRT-2F-01
./simulate.py offline     --printer PRT-2F-01
```

| Scenario | Status code (`stat_cd`) | Error code | Other |
|---|---|---|---|
| `jam` | 3 | 101 | |
| `toner-low` | 1 | 102 | toner 8 % |
| `toner-empty` | 3 | 103 | toner 0 % |
| `cover-open` | 3 | 104 | |
| `offline` | 2 | 105 | |

The legacy tables use numeric codes and leave decoding to the reader; the device data product decodes them (see [device.md](device.md)). `--printer` is the device tag and defaults to `PRT-2F-01`. `--user` is optional: with it, a failed print job of that person is recorded on the faulty printer.

## Random traffic

```sh
./simulate.py              # print jobs from frank, grace, heidi, ivan and judy; about 5 percent of the jobs hit a fault
./simulate.py --speed 10   # ten times faster
```

Stop it with Ctrl+C.

## Back to normal

```sh
./simulate.py reset        # every printer online, no error, toner refilled
```

`./simulate.py --help` lists all options. To see the device tags:

```sh
docker exec postgresql psql -U printmgmt -d devices -c "SELECT dvc_tg, stat_cd, err_cd, ton_pct FROM pm.dvc ORDER BY 1"
```

## Check that it arrived

The change flows through the device data product (see [device.md](device.md)):

- Kafka topic `pub.devices.device.state.v1` holds the new status, error code and toner level.
- The device GraphQL API at http://localhost:28804/graphql returns it (token required, see [device.md](device.md)).

## Let the ticket advisor react

1. Cause a fault, for example `./simulate.py jam --printer PRT-2F-01 --user frank`.
2. Create a ticket as frank with the device tag `PRT-2F-01`, in the legacy UI at http://localhost:28800 or with the add-comment command.
3. The ticket advisor comments on the ticket with what it finds for that printer. Read the comment in the UI or through the ticket GraphQL API (see [ticket-state.md](ticket-state.md)).
4. Run `./simulate.py reset` when you are done.

Cause the fault before you create the ticket, otherwise the advisor comments on a healthy printer.
