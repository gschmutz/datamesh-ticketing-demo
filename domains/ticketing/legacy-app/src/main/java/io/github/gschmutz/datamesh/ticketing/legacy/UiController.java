package io.github.gschmutz.datamesh.ticketing.legacy;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
public class UiController {

    private final TicketService service;

    public UiController(TicketService service) {
        this.service = service;
    }

    @GetMapping("/")
    public String list(@RequestParam(required = false) String reporter, @RequestParam(required = false) Status status,
                       Model model) {
        var all = service.list(reporter, null, null);
        var counts = new java.util.HashMap<String, Long>();
        for (Status s : Status.values()) counts.put(s.name(), all.stream().filter(t -> t.status() == s).count());
        model.addAttribute("counts", counts);
        model.addAttribute("total", all.size());
        model.addAttribute("tickets", status == null ? all : all.stream().filter(t -> t.status() == status).toList());
        model.addAttribute("reporter", reporter);
        model.addAttribute("status", status);
        model.addAttribute("statuses", Status.values());
        return "list";
    }

    @GetMapping("/tickets/new")
    public String form(Model model) {
        model.addAttribute("priorities", Priority.values());
        return "new";
    }

    @PostMapping("/tickets")
    public String create(@RequestParam String title, @RequestParam(required = false) String description,
                         @RequestParam Priority priority, @RequestParam String reporter) {
        var t = service.create(new Requests.CreateTicket(title, description, priority, reporter), null).ticket();
        return "redirect:/tickets/" + t.id();
    }

    @GetMapping("/tickets/{id}")
    public String detail(@PathVariable long id, Model model) {
        Ticket t = service.get(id);
        model.addAttribute("ticket", t);
        model.addAttribute("nextStatuses", t.status().allowedNext());
        return "detail";
    }

    @PostMapping("/tickets/{id}/status")
    public String status(@PathVariable long id, @RequestParam Status status, @RequestParam(required = false) String assignee,
                         RedirectAttributes ra) {
        try {
            service.update(id, new Requests.UpdateTicket(status, assignee, null));
        } catch (TicketService.InvalidTransitionException e) {
            ra.addFlashAttribute("error", e.getMessage());
        }
        return "redirect:/tickets/" + id;
    }

    @PostMapping("/tickets/{id}/assign")
    public String assign(@PathVariable long id, @RequestParam String assignee) {
        service.update(id, new Requests.UpdateTicket(null, assignee, null));
        return "redirect:/tickets/" + id;
    }

    @PostMapping("/tickets/{id}/comments")
    public String comment(@PathVariable long id, @RequestParam String author, @RequestParam String text) {
        service.addComment(id, new Requests.AddComment(author, text));
        return "redirect:/tickets/" + id;
    }
}
