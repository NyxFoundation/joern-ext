// SPDX-License-Identifier: MIT
pragma solidity ^0.8.20;

contract Vault {
    mapping(address => uint256) public balances;

    function deposit() external payable {
        balances[msg.sender] += msg.value;
    }

    function withdraw(address payable to, uint256 amount) external {
        require(balances[msg.sender] >= amount, "insufficient");
        to.call{value: amount}("");
        balances[msg.sender] -= amount;
    }
}
