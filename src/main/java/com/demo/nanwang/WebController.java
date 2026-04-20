package com.demo.nanwang;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

@Controller
public class WebController {

    @GetMapping("/")
    public String root() {
        return "forward:/service-cable-positioning/index.html";
    }

    @GetMapping("/service-cable-positioning")
    public String serviceBase() {
        return "forward:/service-cable-positioning/index.html";
    }

    @GetMapping("/service-cable-positioning/")
    public String serviceRoot() {
        return "forward:/service-cable-positioning/index.html";
    }

    @GetMapping("/service-cable-positioning/config")
    public String serviceConfig() {
        return "forward:/service-cable-positioning/config.html";
    }

    @GetMapping("/service-cable-positioning/epc-mapping")
    public String serviceEpcMapping() {
        return "forward:/service-cable-positioning/epc-mapping.html";
    }
}
